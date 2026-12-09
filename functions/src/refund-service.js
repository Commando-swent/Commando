// AI assistance: OpenAI Codex. Trusted cancellation refunds reuse the payment backend.
const { FieldValue, Timestamp } = require("firebase-admin/firestore");
const { currency, creationRetryWindowMs, requireCondition, validDocumentId, newReservation } = require("./payment-contract");

/** Reserves a full captured-payment refund before calling Stripe outside transactions. */
function createRefundService({ db, provider, now, recoverHandoff }) {
  const ref = (collection, id) => db.collection(collection).doc(id);

  async function context(tx, uid, id) {
    requireCondition(validDocumentId(id), "invalid-argument", "A valid orderId is required.");
    const order = (await tx.get(ref("orders", id))).data();
    requireCondition(order && validDocumentId(order.tripId), "not-found", "Order not found.");
    const owner = (await tx.get(ref("trips", order.tripId))).data()?.ownerId;
    requireCondition(uid === order.requesterId || uid === owner,
      "permission-denied", "Only participants can access a refund.");
    const docs = await tx.getAll(ref("payments", id), ref("stripePayments", id),
      ref("refunds", id), ref("stripeRefunds", id), ref("orderSettlements", id));
    const [payment, captured, refund, operation, settlement] = docs.map((doc) => doc.data());
    return { order, owner, payment, captured, refund, operation, settlement };
  }

  function capturedPayment(c, id) {
    requireCondition(c.payment?.provider === "stripe" && c.payment.status === "CONFIRMED",
      "failed-precondition", "A captured Stripe payment is required.", { reason: "NOT_CAPTURED" });
    requireCondition(c.payment.orderId === id && c.payment.requesterId === c.order.requesterId &&
      Number.isSafeInteger(c.payment.amountCents) && c.payment.amountCents > 0 &&
      c.captured?.amountCents === c.payment.amountCents && validDocumentId(c.captured.operationId) &&
      validDocumentId(c.captured.intentId), "data-loss", "The captured payment is inconsistent.");
  }

  function remainingCapture(payment, settlement) {
    if (!settlement) return payment.amountCents;
    requireCondition(settlement.status === "CONFIRMED" && settlement.capturedCents === payment.amountCents &&
      Number.isSafeInteger(settlement.refundedCents) && settlement.refundedCents >= 0 &&
      Number.isSafeInteger(settlement.finalAmountCents) && settlement.finalAmountCents >= 0 &&
      payment.amountCents - settlement.refundedCents === settlement.finalAmountCents,
    "failed-precondition", "Resolve the handoff refund before cancelling.", { reason: "INELIGIBLE" });
    return settlement.finalAmountCents;
  }

  function matchingRefund(c, id) {
    return c.operation && c.refund &&
      (c.operation.cancellationRequestedAt === undefined || c.operation.cancellationRequestedAt instanceof Timestamp) &&
      ["PENDING", "CONFIRMED", "FAILED", "UNCERTAIN"].includes(c.refund.status) &&
      [c.order.requesterId, c.owner].includes(c.refund.requestedBy) && c.refund.operationId === "refund-" + id &&
      c.refund.orderId === id && c.refund.paymentId === id &&
      c.refund.requesterId === c.order.requesterId && c.refund.amountCents === remainingCapture(c.payment, c.settlement) &&
      c.operation.paymentOperationId === c.captured.operationId &&
      c.operation.intentId === c.captured.intentId && c.operation.amountCents === c.refund.amountCents;
  }

  async function reserve(uid, id, retryOf = null) {
    return db.runTransaction(async (tx) => {
      const c = await context(tx, uid, id);
      capturedPayment(c, id);
      if (c.refund || c.operation) {
        requireCondition(matchingRefund(c, id), "data-loss", "The refund operation is inconsistent.");
        if (c.refund.status === "CONFIRMED") return { status: "CONFIRMED" };
      }
      requireCondition(c.order.status === "ACCEPTED" && uid === c.owner,
        "failed-precondition", "This caller cannot cancel this order.", { reason: "INELIGIBLE" });
      if (c.operation && !(c.refund.status === "FAILED" && retryOf === c.operation.operationId)) {
        return { ...c.operation, status: c.refund.status };
      }
      const operation = { ...newReservation(now), paymentOperationId: c.captured.operationId,
        intentId: c.captured.intentId, amountCents: remainingCapture(c.payment, c.settlement) };
      // Persist the first authorized request before Stripe. Legacy attempts keep unknown time.
      if (!c.operation || c.operation.cancellationRequestedAt !== undefined) {
        operation.cancellationRequestedAt = c.operation?.cancellationRequestedAt ?? FieldValue.serverTimestamp();
      }
      const status = operation.amountCents === 0 ? "CONFIRMED" : "PENDING";
      tx.set(ref("stripeRefunds", id), operation);
      tx.set(ref("refunds", id), { operationId: "refund-" + id, orderId: id, paymentId: id,
        requesterId: c.order.requesterId, requestedBy: c.refund?.requestedBy ?? uid,
        amountCents: operation.amountCents, status, updatedAt: FieldValue.serverTimestamp() });
      return { ...operation, status };
    });
  }

  async function markUncertain(id, operation) {
    return db.runTransaction(async (tx) => {
      const [privateDoc, publicDoc] = await tx.getAll(ref("stripeRefunds", id), ref("refunds", id));
      const refund = publicDoc.data();
      if (privateDoc.data()?.operationId !== operation.operationId || !refund) return null;
      if (["CONFIRMED", "FAILED"].includes(refund.status)) return refund.status;
      tx.update(publicDoc.ref, { status: "UNCERTAIN", updatedAt: FieldValue.serverTimestamp() });
      return "UNCERTAIN";
    });
  }

  async function reconcileRefund(result, expectedAttempt = null) {
    const id = result?.metadata?.commandoOrderId;
    if (expectedAttempt && id !== expectedAttempt.orderId) return null;
    const intentId = typeof result?.payment_intent === "string" ? result.payment_intent : result?.payment_intent?.id;
    if (!validDocumentId(id) || !validDocumentId(result.id) || result.currency !== currency || result.livemode === true) return null;
    return db.runTransaction(async (tx) => {
      const docs = await tx.getAll(ref("stripeRefunds", id), ref("refunds", id),
        ref("stripePayments", id), ref("payments", id), ref("orderSettlements", id));
      const [operation, refund, paymentOperation, payment, settlement] = docs.map((doc) => doc.data());
      if (expectedAttempt) requireCondition(operation?.operationId === expectedAttempt.operationId,
        "aborted", "The refund attempt changed. Refresh its status.");
      if (!operation || !refund || refund.orderId !== id || refund.paymentId !== id ||
          refund.requesterId !== payment?.requesterId || payment?.provider !== "stripe" || payment.status !== "CONFIRMED" ||
          operation.operationId !== result.metadata.commandoOperationId ||
          operation.paymentOperationId !== result.metadata.commandoPaymentOperationId ||
          operation.paymentOperationId !== paymentOperation?.operationId ||
          operation.intentId !== paymentOperation.intentId || operation.intentId !== intentId ||
          result.amount !== operation.amountCents || refund.amountCents !== operation.amountCents ||
          remainingCapture(payment, settlement) !== operation.amountCents || refund.operationId !== "refund-" + id ||
          (operation.refundId && operation.refundId !== result.id)) return null;
      if (refund.status === "CONFIRMED") return "CONFIRMED";
      const status = result.status === "succeeded" ? "CONFIRMED" :
        ["failed", "canceled"].includes(result.status) ? "FAILED" :
        ["pending", "requires_action"].includes(result.status) ? "PENDING" : "UNCERTAIN";
      if (refund.status === "FAILED" && !["FAILED", "CONFIRMED"].includes(status)) return "FAILED";
      if (!operation.refundId) tx.update(docs[0].ref, { refundId: result.id });
      if (refund.status !== status) tx.update(docs[1].ref, { status, updatedAt: FieldValue.serverTimestamp() });
      return status;
    });
  }

  async function resolve(id, operation) {
    if (operation.status === "CONFIRMED") return { status: "CONFIRMED" };
    try {
      let result;
      if (operation.refundId) result = await provider.getRefund(operation.refundId);
      else if (now() - operation.reservedAt < creationRetryWindowMs) {
        // Reuse the same idempotency key when a provider reply was lost, never a new operation.
        try {
          result = await provider.createRefund(id, operation);
        } catch {
          // Stripe also caches 500 replies: look up the attempt before waiting for a webhook.
          result = await provider.findRefund(operation.intentId, operation.operationId);
        }
      } else result = await provider.findRefund(operation.intentId, operation.operationId);
      if (!result) {
        const status = await markUncertain(id, operation);
        requireCondition(status, "aborted", "The refund attempt changed. Refresh its status.");
        return { status };
      }
      const status = await reconcileRefund(result, { orderId: id, operationId: operation.operationId });
      requireCondition(status, "data-loss", "Stripe returned an unrecognized refund.");
      return { status };
    } catch (error) {
      await markUncertain(id, operation);
      throw error;
    }
  }

  async function startRefund(uid, id) {
    let operation = await reserve(uid, id);
    const wasFailed = operation.status === "FAILED";
    const result = await resolve(id, operation);
    if (!wasFailed || result.status !== "FAILED") return result;
    // Verify the existing provider attempt before reserving a replacement after definitive failure.
    operation = await reserve(uid, id, operation.operationId);
    return resolve(id, operation);
  }

  async function getRefundStatus(uid, id) {
    const c = await db.runTransaction((tx) => context(tx, uid, id));
    if (!c.operation && !c.refund) {
      // Order Details already refreshes the cancellation refund for both participants.
      // Recover the existing handoff attempt without presenting it as a cancellation refund.
      if (uid === c.order.requesterId && c.order.status === "ACCEPTED" &&
          ["PENDING", "UNCERTAIN", "FAILED"].includes(c.settlement?.status)) {
        await recoverHandoff(uid, id);
      }
      return { status: null };
    }
    if (!c.operation && c.payment?.provider !== "stripe") return { status: null };
    capturedPayment(c, id);
    requireCondition(matchingRefund(c, id), "data-loss", "The refund operation is inconsistent.");
    return resolve(id, { ...c.operation, status: c.refund.status });
  }

  return { startRefund, getRefundStatus, reconcileRefund };
}

module.exports = { createRefundService };
