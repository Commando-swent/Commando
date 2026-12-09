// AI assistance: OpenAI Codex. Trusted unpaid order closure (#603).
const { FieldValue, Timestamp } = require("firebase-admin/firestore");
const { requireCondition, validDocumentId } = require("./payment-contract");

/** Compares the optional immutable deadline with the trusted server clock. */
function paymentDeadlineReached(deadline, now) {
  if (deadline === undefined) return false;
  requireCondition(deadline instanceof Timestamp, "data-loss", "Invalid payment deadline.");
  return now >= deadline.toMillis();
}

/** Closes a definitively unpaid order without recording a reliability penalty. */
async function expireUnpaidOrder(db, uid, orderId, now = Date.now) {
  const orderRef = db.doc(`orders/${orderId}`);
  return db.runTransaction(async (tx) => {
    const order = (await tx.get(orderRef)).data();
    requireCondition(order && validDocumentId(order.tripId), "not-found", "Order not found.");
    const tripRef = db.doc(`trips/${order.tripId}`);
    const trip = (await tx.get(tripRef)).data();
    requireCondition(trip?.ownerId === uid && order.requesterId !== uid,
      "permission-denied", "Only the Commando can close this order.");
    if (order.status === "CANCELLED" && order.expiredUnpaid === true) return {};
    requireCondition(order.status === "ACCEPTED" && paymentDeadlineReached(order.paymentDueAt, now()),
      "failed-precondition", "This order cannot expire yet.");

    const [paymentDoc, attemptDoc, refund, settlement, lateRefund] = await tx.getAll(
      db.doc(`payments/${orderId}`), db.doc(`stripePayments/${orderId}`),
      db.doc(`refunds/${orderId}`), db.doc(`orderSettlements/${orderId}`),
      db.doc(`stripeLateCaptureRefunds/${orderId}`));
    const payment = paymentDoc.data();
    const attempt = attemptDoc.data();
    // FAILED may mean a canceled intent, a definitively missing intent, or a late capture.
    // Only recovery's released attempts without any refund/settlement evidence may expire.
    const released = payment?.status === "FAILED" && payment.provider === "stripe" &&
      payment.orderId === orderId && payment.requesterId === order.requesterId &&
      ["CARD", "TWINT"].includes(payment.method) &&
      Number.isSafeInteger(payment.amountCents) && payment.amountCents > 0 &&
      validDocumentId(attempt?.operationId) && (validDocumentId(attempt.intentId) ||
        (attempt.intentId === undefined && attempt.abandoned === true &&
          Number.isSafeInteger(attempt.termsRevision) && attempt.termsRevision >= 0)) &&
      attempt.method === payment.method && attempt.amountCents === payment.amountCents;
    requireCondition(((!payment && !attempt) || released) && !refund.exists && !settlement.exists && !lateRefund.exists,
      "failed-precondition", "Refresh payment status before closing this order.");

    requireCondition(Number.isSafeInteger(trip.openOrderCount) && trip.openOrderCount > 0,
      "failed-precondition", "Invalid open-order count.");
    const counters = { openOrderCount: FieldValue.increment(-1) };
    if (trip.capacity !== undefined) {
      requireCondition(Number.isSafeInteger(trip.capacity) && Number.isSafeInteger(trip.acceptedOrderCount) &&
        trip.acceptedOrderCount > 0 && trip.acceptedOrderCount <= trip.capacity,
      "failed-precondition", "Invalid trip capacity.");
      counters.acceptedOrderCount = FieldValue.increment(-1);
    }
    tx.update(orderRef, { status: "CANCELLED", expiredUnpaid: true });
    tx.update(tripRef, counters);
    tx.set(db.doc(`tripOrderCounterWrites/${order.tripId}`), { lastOrderId: orderId });
    tx.create(db.doc(`orderEvents/${orderId}_ORDER_EXPIRED`), {
      orderId, type: "ORDER_EXPIRED", recipientId: order.requesterId, occurredAt: FieldValue.serverTimestamp(),
    });
    return {};
  });
}

module.exports = { expireUnpaidOrder, paymentDeadlineReached };
