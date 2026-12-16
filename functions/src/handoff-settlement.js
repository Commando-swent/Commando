// AI assistance: OpenAI Codex. Freezes final CHF amounts and reconciles the handoff refund.
// AI assistance: Claude Code; skipped items are not charged (#655).
const { createHash } = require("node:crypto");
const { FieldValue } = require("firebase-admin/firestore");
const { frozenAgreement } = require("./order-negotiation");
const {
  currency, creationRetryWindowMs, requireCondition, validDocumentId, newReservation,
  refundStatusFromProvider,
} = require("./payment-contract");
// Mirrors REPLACEMENT_ANSWER_WINDOW_MINUTES in model/Substitution.kt and firestore.rules (#675).
const replacementWindowMs = 5 * 60 * 1000;

// A "Skip it" item the Commando confirmed not buying (skippedItems, #655) is not charged.
function finalAmount(order, proposals, skips, at) {
  return order.items.reduce((total, item, index) => {
    const proposal = proposals[index];
    const skip = skips[index];
    if (skip) {
      requireCondition(skip.productId === item.productId && !proposal,
        "failed-precondition", "Invalid skipped item.");
      return total;
    }
    if (!proposal) return total + item.unitPriceCents * item.quantity;
    requireCondition(proposal.productId === item.productId &&
      Number.isSafeInteger(proposal.unitPriceCents) && proposal.unitPriceCents >= 0 &&
      proposal.unitPriceCents <= item.unitPriceCents && ["PENDING", "ACCEPTED", "DECLINED"].includes(proposal.response),
    "failed-precondition", "Invalid replacement outcome.");
    if (proposal.response === "ACCEPTED") return total + proposal.unitPriceCents * item.quantity;
    if (proposal.response === "PENDING") {
      requireCondition(proposal.proposedAt?.toMillis() + replacementWindowMs <= at,
        "failed-precondition", "A replacement is waiting for an answer.", { reason: "REPLACEMENT_PENDING" });
    }
    return total;
  }, order.commissionCents);
}

function requireHandoffAccess(order, owner, uid, existingOnly) {
  if (existingOnly) {
    requireCondition(order.requesterId === uid, "permission-denied", "Only the requester can recover this settlement.");
    return;
  }
  requireCondition(owner === uid && order.requesterId !== uid,
    "permission-denied", "Only the Commando can prepare handoff.");
}

function requireConfirmedCapture(captured, paymentOp, agreement, order, orderId) {
  requireCondition(captured?.provider === "stripe" && captured.status === "CONFIRMED" &&
    captured.orderId === orderId && captured.requesterId === order.requesterId &&
    captured.amountCents === agreement.totalCents && paymentOp?.termsRevision === agreement.revision &&
    paymentOp.amountCents === captured.amountCents && validDocumentId(paymentOp.intentId) &&
    validDocumentId(paymentOp.operationId), "failed-precondition", "Stripe has not confirmed this payment.",
  { reason: "PAYMENT_UNCONFIRMED" });
}

function canReuseSettlementSummary(summary, orderStatus, existingOnly) {
  return (existingOnly && (!summary || summary.status === "CONFIRMED")) ||
    (summary && ["READY_FOR_HANDOFF", "DELIVERED"].includes(orderStatus));
}

function createHandoffSettlement({ db, provider, now = Date.now }) {
  const ref = (collection, id) => db.collection(collection).doc(id);

  async function reserve(uid, orderId, existingOnly, retryOf) {
    return db.runTransaction(async (tx) => {
      const orderRef = ref("orders", orderId);
      const order = (await tx.get(orderRef)).data();
      requireCondition(order && validDocumentId(order.tripId), "not-found", "Order not found.");
      const [trip, payment, capture, cancelRefund, summaryDoc, operationDoc] = await tx.getAll(
        ref("trips", order.tripId), ref("payments", orderId), ref("stripePayments", orderId),
        ref("refunds", orderId), ref("orderSettlements", orderId), ref("stripeHandoffRefunds", orderId));
      const owner = trip.data()?.ownerId;
      requireHandoffAccess(order, owner, uid, existingOnly);
      const summary = summaryDoc.data();
      if (canReuseSettlementSummary(summary, order.status, existingOnly)) return { summary };
      requireCondition(order.status === "ACCEPTED" && !cancelRefund.exists,
        "failed-precondition", "This order is no longer eligible for handoff.");
      const captured = payment.data();
      const paymentOp = capture.data();
      const agreement = frozenAgreement(order, owner);
      requireConfirmedCapture(captured, paymentOp, agreement, order, orderId);
      const operation = operationDoc.data();
      if (summary) {
        if (summary.status === "CONFIRMED") return { summary };
        requireCondition(operation && operation.paymentOperationId === paymentOp.operationId &&
          operation.amountCents === summary.capturedCents - summary.finalAmountCents,
        "data-loss", "The settlement attempt is inconsistent.");
        if (summary.status !== "FAILED" || operation.operationId !== retryOf) return { summary, operation };
      }
      const outcomes = async (collection) => (await tx.getAll(...order.items.map((item) =>
        orderRef.collection(collection).doc(createHash("sha256").update(item.productId).digest("hex")))))
        .map((doc) => doc.data());
      const amount = summary?.finalAmountCents ?? finalAmount(order,
        await outcomes("replacementProposals"), await outcomes("skippedItems"), now());
      const refundCents = captured.amountCents - amount;
      const record = { orderId, requesterId: order.requesterId, termsRevision: agreement.revision,
        capturedCents: captured.amountCents, finalAmountCents: amount, refundedCents: 0,
        status: refundCents === 0 ? "CONFIRMED" : "PENDING", updatedAt: FieldValue.serverTimestamp() };
      tx.set(summaryDoc.ref, record);
      if (!summary) tx.create(ref("orderEvents", orderId + "_ORDER_FINAL_AMOUNT"), {
        orderId, recipientId: order.requesterId, type: "ORDER_FINAL_AMOUNT",
        occurredAt: FieldValue.serverTimestamp(),
      });
      if (refundCents === 0) return { summary: record };
      const attempt = { ...newReservation(now), amountCents: refundCents,
        paymentOperationId: paymentOp.operationId, intentId: paymentOp.intentId };
      tx.set(operationDoc.ref, attempt);
      return { summary: record, operation: attempt };
    });
  }

  async function reconcileHandoffRefund(refund, expectedOperation) {
    const id = refund?.metadata?.commandoOrderId;
    if (!validDocumentId(id) || !validDocumentId(refund.id) || refund.currency !== currency ||
      !Number.isSafeInteger(refund.amount) || refund.amount <= 0 ||
      refund.livemode === true || (expectedOperation && id !== expectedOperation.orderId)) return null;
    return db.runTransaction(async (tx) => {
      const [operationDoc, summaryDoc] = await tx.getAll(ref("stripeHandoffRefunds", id), ref("orderSettlements", id));
      const op = operationDoc.data();
      const summary = summaryDoc.data();
      if (!op || !summary || op.operationId !== refund.metadata.commandoOperationId ||
        (expectedOperation && expectedOperation.operationId !== op.operationId) ||
        op.paymentOperationId !== refund.metadata.commandoPaymentOperationId ||
        refund.payment_intent !== op.intentId || refund.amount !== op.amountCents ||
        summary.capturedCents - summary.finalAmountCents !== op.amountCents ||
        (op.refundId && op.refundId !== refund.id)) return null;
      if (summary.status === "CONFIRMED") return summary.status;
      const status = refundStatusFromProvider(refund.status);
      if (summary.status === "FAILED" && !["FAILED", "CONFIRMED"].includes(status)) return summary.status;
      if (!op.refundId) tx.update(operationDoc.ref, { refundId: refund.id });
      tx.update(summaryDoc.ref, { status, refundedCents: status === "CONFIRMED" ? refund.amount : 0,
        updatedAt: FieldValue.serverTimestamp() });
      if (status === "CONFIRMED") tx.create(ref("orderEvents", id + "_ORDER_PARTIAL_REFUND"), {
        orderId: id, recipientId: summary.requesterId, type: "ORDER_PARTIAL_REFUND",
        occurredAt: FieldValue.serverTimestamp(),
      });
      return status;
    });
  }

  async function resolve(orderId, operation) {
    let refund;
    try {
      if (operation.refundId) refund = await provider.getRefund(operation.refundId);
      else if (now() - operation.reservedAt < creationRetryWindowMs) {
        try {
          refund = await provider.createRefund(orderId, operation);
        } catch {
          refund = await provider.findRefund(operation.intentId, operation.operationId);
        }
      } else refund = await provider.findRefund(operation.intentId, operation.operationId);
    } catch {
      // Transport errors preserve the same reservation and block other money movement.
    }
    if (refund) {
      const status = await reconcileHandoffRefund(refund, { orderId, operationId: operation.operationId });
      requireCondition(status, "aborted", "The refund attempt changed. Refresh its status.");
      return { status, retryable: ["failed", "canceled"].includes(refund.status) };
    }
    const status = await db.runTransaction(async (tx) => {
      const [operationDoc, summary] = await tx.getAll(ref("stripeHandoffRefunds", orderId), ref("orderSettlements", orderId));
      requireCondition(operationDoc.data()?.operationId === operation.operationId,
        "aborted", "The refund attempt changed. Refresh its status.");
      const status = summary.data().status;
      if (["CONFIRMED", "FAILED"].includes(status)) return status;
      tx.update(summary.ref, { status: "UNCERTAIN", updatedAt: FieldValue.serverTimestamp() });
      return "UNCERTAIN";
    });
    return { status, retryable: false };
  }

  async function settle(uid, orderId, existingOnly) {
    requireCondition(validDocumentId(orderId), "invalid-argument", "A valid orderId is required.");
    let { summary, operation } = await reserve(uid, orderId, existingOnly);
    if (!operation) return { status: summary?.status ?? null };
    let { status, retryable } = await resolve(orderId, operation);
    if (status === "FAILED" && retryable && summary.status === "FAILED") {
      ({ summary, operation } = await reserve(uid, orderId, existingOnly, operation.operationId));
      status = operation ? (await resolve(orderId, operation)).status : summary.status;
    }
    return { status };
  }

  return {
    prepareHandoff: (uid, orderId) => settle(uid, orderId, false),
    recoverHandoff: (uid, orderId) => settle(uid, orderId, true),
    reconcileHandoffRefund,
  };
}

module.exports = { createHandoffSettlement, finalAmount };
