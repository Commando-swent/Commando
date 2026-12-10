// AI assistance: OpenAI Codex. Refunds provider captures that reach an already cancelled order.
const {
  creationRetryWindowMs, currency, newReservation, requireCondition, validDocumentId,
  refundStatusFromProvider,
} = require("./payment-contract");

function createLateCaptureRefund({ db, provider, now }) {
  const ref = (id) => db.collection("stripeLateCaptureRefunds").doc(id);

  async function reserve(tx, orderId, payment, intentId) {
    const [late, regular, partial] = await tx.getAll(ref(orderId),
      db.collection("stripeRefunds").doc(orderId), db.collection("stripeHandoffRefunds").doc(orderId));
    const previous = late.data();
    if (previous) {
      requireCondition(previous.intentId === intentId && previous.paymentOperationId === payment.operationId,
        "data-loss", "The cancelled order has a different refund reservation.");
      return previous;
    }
    // An ordinary cancellation already refunds a confirmed capture (net of any partial refund).
    // Never compete with it or refund the same captured funds twice.
    if (regular.exists) {
      const cancellation = regular.data();
      requireCondition(cancellation.intentId === intentId &&
        cancellation.paymentOperationId === payment.operationId,
      "data-loss", "The ordinary cancellation refund points to a different capture.");
      return null;
    }
    requireCondition(!partial.exists, "data-loss", "Unexpected partial refund on a late capture.");
    const operation = { ...newReservation(now), paymentOperationId: payment.operationId,
      intentId, amountCents: payment.amountCents, status: "PENDING" };
    tx.create(late.ref, operation);
    return operation;
  }

  async function reconcile(refund) {
    const orderId = refund?.metadata?.commandoOrderId;
    if (!validDocumentId(orderId) || !validDocumentId(refund.id) ||
        refund.currency !== currency || refund.livemode !== false) return null;
    return db.runTransaction(async (tx) => {
      const snapshot = await tx.get(ref(orderId));
      const operation = snapshot.data();
      if (!operation || operation.operationId !== refund.metadata.commandoOperationId ||
          operation.paymentOperationId !== refund.metadata.commandoPaymentOperationId ||
          operation.intentId !== refund.payment_intent || operation.amountCents !== refund.amount ||
          (operation.refundId && operation.refundId !== refund.id)) return null;
      if (operation.status === "CONFIRMED") return operation.status;
      const providerStatus = refundStatusFromProvider(refund.status);
      const status = providerStatus === "UNCERTAIN" ? "PENDING" : providerStatus;
      if (operation.status === "FAILED" && status === "PENDING") return "FAILED";
      if (operation.status !== status || !operation.refundId) {
        tx.update(snapshot.ref, { refundId: refund.id, status });
      }
      return status;
    });
  }

  async function resolve(orderId, operation) {
    if (operation.status === "CONFIRMED") return;
    let refund;
    if (operation.refundId) refund = await provider.getRefund(operation.refundId);
    else if (now() - operation.reservedAt < creationRetryWindowMs) {
      try {
        refund = await provider.createRefund(orderId, operation);
      } catch {
        refund = await provider.findRefund(operation.intentId, operation.operationId);
      }
    } else refund = await provider.findRefund(operation.intentId, operation.operationId);
    requireCondition(refund, "unavailable", "The late capture refund needs reconciliation.");
    const status = await reconcile(refund);
    requireCondition(status && status !== "FAILED", "unavailable", "The late capture refund needs attention.");
  }

  return { reserve, reconcile, resolve };
}

module.exports = { createLateCaptureRefund };
