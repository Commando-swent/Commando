// AI assistance: OpenAI Codex. Reserves and reconciles one sandbox Stripe transfer per delivered order.
const { FieldValue } = require("firebase-admin/firestore");
const { creationRetryWindowMs, currency, newReservation, requireCondition, validDocumentId } =
  require("./payment-contract");
const { requireProblemResolved } = require("./order-problems");

async function identifyCharge(provider, orderId, operation, expectedCurrency) {
  const intent = await provider.getPayment(operation.intentId);
  requireCondition(intent.id === operation.intentId && intent.livemode === false &&
    intent.status === "succeeded" && intent.amount_received === operation.capturedCents &&
    intent.currency === expectedCurrency && intent.metadata?.commandoOrderId === orderId &&
    intent.metadata?.commandoOperationId === operation.paymentOperationId &&
    intent.metadata?.commandoAccountId === operation.accountId && validDocumentId(intent.latest_charge),
  "data-loss", "Stripe returned an inconsistent capture.");
  const charge = await provider.getCharge(intent.latest_charge);
  requireCondition(charge.id === intent.latest_charge && charge.payment_intent === intent.id &&
    charge.livemode === false && charge.captured === true && charge.currency === expectedCurrency &&
    charge.amount_captured === operation.capturedCents && charge.amount_refunded === operation.refundedCents,
  "failed-precondition", "Stripe refunds have not reached the settled amount.");
  return charge.id;
}

function createOrderPayout({ db, getProvider, now = Date.now }) {
  const ref = (collection, id) => db.collection(collection).doc(id);

  async function reserve(orderId) {
    return db.runTransaction(async (tx) => {
      const order = (await tx.get(ref("orders", orderId))).data();
      if (order?.status !== "DELIVERED" || !validDocumentId(order.tripId)) return null;
      const docs = await tx.getAll(ref("trips", order.tripId), ref("payments", orderId),
        ref("stripePayments", orderId), ref("orderSettlements", orderId), ref("refunds", orderId),
        ref("stripeOrderPayouts", orderId), ref("orderPayouts", orderId));
      const [trip, payment, capture, settlement, cancellation, operation, payout] = docs.map((doc) => doc.data());
      if (["SENT", "NO_PAYOUT"].includes(payout?.status)) return null;
      if (payment?.provider !== "stripe" || payment.status !== "CONFIRMED" ||
          settlement?.status !== "CONFIRMED" || cancellation) return null;

      const commandoId = trip?.ownerId;
      const amountCents = settlement.finalAmountCents;
      requireCondition(validDocumentId(commandoId) && commandoId !== order.requesterId &&
        payment.orderId === orderId && payment.requesterId === order.requesterId &&
        settlement.orderId === orderId && settlement.requesterId === order.requesterId &&
        Number.isSafeInteger(amountCents) && amountCents >= 0 &&
        Number.isSafeInteger(settlement.refundedCents) && settlement.refundedCents >= 0 &&
        payment.amountCents === settlement.capturedCents &&
        payment.amountCents - settlement.refundedCents === amountCents &&
        Number.isSafeInteger(settlement.termsRevision) &&
        settlement.termsRevision === order.agreedTerms?.revision &&
        capture?.termsRevision === settlement.termsRevision && capture?.amountCents === payment.amountCents &&
        validDocumentId(capture.intentId) && validDocumentId(capture.operationId) && validDocumentId(capture.accountId),
      "data-loss", "The delivered order has inconsistent payment data.");

      await requireProblemResolved(tx, db, orderId);
      const accountId = (await tx.get(ref("stripeBeneficiaries", commandoId))).data()?.accountId;
      requireCondition(accountId === capture.accountId, "failed-precondition", "The payout account changed.");
      const fixed = { orderId, commandoId, amountCents };
      if (operation || payout) {
        requireCondition(operation && payout?.status === "PENDING" &&
          payout.commandoId === commandoId && payout.amountCents === amountCents &&
          operation.accountId === accountId && operation.intentId === capture.intentId &&
          operation.paymentOperationId === capture.operationId && operation.amountCents === amountCents,
        "data-loss", "The payout reservation is inconsistent.");
        return operation;
      }
      tx.create(docs[6].ref, { ...fixed, status: amountCents ? "PENDING" : "NO_PAYOUT",
        updatedAt: FieldValue.serverTimestamp() });
      if (amountCents === 0) return null;
      const attempt = { ...newReservation(now), accountId, amountCents, intentId: capture.intentId,
        paymentOperationId: capture.operationId, capturedCents: payment.amountCents,
        refundedCents: settlement.refundedCents };
      tx.create(docs[5].ref, attempt);
      return attempt;
    });
  }

  async function reconcile(orderId, operation, transfer) {
    requireCondition(transfer?.livemode === false && transfer.currency === currency &&
      transfer.destination === operation.accountId && transfer.amount === operation.amountCents &&
      transfer.source_transaction === operation.chargeId &&
      transfer.transfer_group === "commando-" + operation.paymentOperationId &&
      transfer.metadata?.commandoOrderId === orderId &&
      transfer.metadata?.commandoOperationId === operation.operationId &&
      transfer.reversed === false && transfer.amount_reversed === 0 && validDocumentId(transfer.id),
    "data-loss", "Stripe returned an inconsistent transfer.");
    await db.runTransaction(async (tx) => {
      const [record, summary] = await tx.getAll(ref("stripeOrderPayouts", orderId), ref("orderPayouts", orderId));
      const saved = record.data();
      requireCondition(saved?.operationId === operation.operationId && saved.chargeId === operation.chargeId &&
        summary.exists &&
        (!saved.transferId || saved.transferId === transfer.id), "data-loss", "The payout reservation changed.");
      if (saved.transferId) return;
      tx.update(record.ref, { transferId: transfer.id });
      tx.update(summary.ref, { status: "SENT", updatedAt: FieldValue.serverTimestamp() });
      tx.create(ref("orderEvents", orderId + "_PAYOUT_SENT"), { orderId, type: "PAYOUT_SENT",
        recipientId: summary.data().commandoId, occurredAt: FieldValue.serverTimestamp() });
    });
  }

  async function send(orderId) {
    const reserved = await reserve(orderId);
    if (!reserved) return;
    const provider = getProvider();
    if (reserved.chargeId) {
      const existing = await provider.findTransfer(orderId, reserved);
      if (existing) return reconcile(orderId, reserved, existing);
    }
    const chargeId = await identifyCharge(provider, orderId, reserved, currency);
    const operation = await db.runTransaction(async (tx) => {
      const record = await tx.get(ref("stripeOrderPayouts", orderId));
      const current = record.data();
      requireCondition(current?.operationId === reserved.operationId &&
        (!current.chargeId || current.chargeId === chargeId),
        "data-loss", "The charge for this payout changed.");
      if (current.chargeId) return current;
      const transferStartedAt = now();
      tx.update(record.ref, { chargeId, transferStartedAt });
      return { ...current, chargeId, transferStartedAt };
    });
    if (operation.transferId) return;
    // Earlier reservations with a pinned charge used reservedAt as their retry clock.
    requireCondition(now() - (operation.transferStartedAt ?? operation.reservedAt) < creationRetryWindowMs,
      "failed-precondition", "The Stripe transfer needs manual reconciliation.");
    const transfer = await provider.createTransfer(orderId, operation);
    await reconcile(orderId, operation, transfer);
  }

  return { send };
}

module.exports = { createOrderPayout };
