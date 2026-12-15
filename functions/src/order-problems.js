// AI assistance: OpenAI Codex. Participant reports; no automatic financial side effects.
const { FieldValue } = require("firebase-admin/firestore");
const { requireCondition, validDocumentId } = require("./payment-contract");

/** Longest report description; mirrors MAX_PROBLEM_DESCRIPTION_LENGTH in the Android model. */
const MAX_DESCRIPTION_LENGTH = 500;
/** Terminal order statuses that close an open report without a refund. */
const ORDER_RESOLUTIONS = new Map([["DELIVERED", "RECEIPT_CONFIRMED"], ["CANCELLED", "ORDER_CANCELLED"]]);

async function reportOrderProblem(db, uid, input) {
  const { orderId, type, description } = input ?? {};
  requireCondition(validDocumentId(orderId) && ["MISSING_ITEMS", "NO_SHOW", "OTHER"].includes(type) &&
    typeof description === "string" && description.trim().length > 0 && description.length <= MAX_DESCRIPTION_LENGTH,
  "invalid-argument", "Provide a problem type and a short description.");
  return db.runTransaction(async (tx) => {
    const order = (await tx.get(db.doc("orders/" + orderId))).data();
    requireCondition(order && validDocumentId(order.tripId), "not-found", "Order not found.");
    const ref = db.doc("orderProblems/" + orderId);
    const [trip, previous, payout] = await tx.getAll(db.doc("trips/" + order.tripId), ref, db.doc("orderPayouts/" + orderId));
    const owner = trip.data()?.ownerId;
    requireCondition(owner && owner !== order.requesterId && [owner, order.requesterId].includes(uid),
      "permission-denied", "Only participants can report an order problem.");
    if (previous.exists) return {}; // One immutable reference per order, including uncertain retries.
    requireCondition(["ACCEPTED", "READY_FOR_HANDOFF"].includes(order.status) && !payout.exists,
      "failed-precondition", "This order can no longer be reported here.");
    tx.create(ref, { type, description: description.trim(), reporterId: uid,
      status: "OPEN", createdAt: FieldValue.serverTimestamp() });
    tx.create(db.doc(`orderEvents/${orderId}_ORDER_PROBLEM`), { orderId, type: "ORDER_PROBLEM",
      recipientId: uid === owner ? order.requesterId : owner, occurredAt: FieldValue.serverTimestamp() });
    return {};
  });
}

/** C8: call inside the SAME transaction that reserves orderPayouts/{orderId}. */
async function requireProblemResolved(tx, db, orderId) {
  const report = (await tx.get(db.doc("orderProblems/" + orderId))).data();
  requireCondition(!report || report.status === "RESOLVED", "failed-precondition", "Resolve the order problem before payout.");
}

/** Triggered by trusted receipt/refund/cancellation changes. A prior refund cannot resolve a later report. */
async function resolveOrderProblem(db, orderId) {
  // Triggers fire on every order, refund and settlement write: most orders have no open report,
  // so skip the transaction for them. The transaction below re-checks the report.
  const current = await db.doc("orderProblems/" + orderId).get();
  if (current.data()?.status !== "OPEN") return;
  return db.runTransaction(async (tx) => {
    const ref = db.doc("orderProblems/" + orderId);
    const [report, order, refund, settlement, payment] = await tx.getAll(ref, db.doc("orders/" + orderId),
      db.doc("refunds/" + orderId), db.doc("orderSettlements/" + orderId), db.doc("payments/" + orderId));
    const problem = report.data();
    if (problem?.status !== "OPEN") return;
    const confirmedAfter = (record) => record?.status === "CONFIRMED" && record.updatedAt &&
      (record.updatedAt.seconds > problem.createdAt.seconds ||
        (record.updatedAt.seconds === problem.createdAt.seconds && record.updatedAt.nanoseconds >= problem.createdAt.nanoseconds));
    const full = refund.data(); const partial = settlement.data();
    const refunded = (payment.data()?.provider === "stripe" && confirmedAfter(full) && full.amountCents > 0) ||
      (confirmedAfter(partial) && partial.refundedCents > 0);
    // Rules cancel a paid order only after its full refund, so nothing is left to pay out.
    const resolution = refunded ? "REFUND_CONFIRMED" : ORDER_RESOLUTIONS.get(order.data()?.status);
    if (resolution) tx.update(ref, { status: "RESOLVED", resolution, resolvedAt: FieldValue.serverTimestamp() });
  });
}
module.exports = { reportOrderProblem, requireProblemResolved, resolveOrderProblem };
