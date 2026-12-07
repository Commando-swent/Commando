// AI assistance: OpenAI Codex. Server-confirmed delivery updates and atomic arrival event.
const { FieldValue } = require("firebase-admin/firestore");
const { requireCondition, validDocumentId } = require("./payment-contract");
const states = new Set(["SHOPPING", "ON_THE_WAY", "ARRIVED", "DELAYED"]);

async function updateDeliveryProgress(db, uid, input) {
  requireCondition(validDocumentId(uid), "unauthenticated", "Sign in to update delivery progress.");
  const { orderId, state } = input ?? {};
  requireCondition(validDocumentId(orderId) && states.has(state), "invalid-argument", "Invalid delivery state.");
  return db.runTransaction(async (tx) => {
    const order = (await tx.get(db.collection("orders").doc(orderId))).data();
    requireCondition(order && validDocumentId(order.tripId), "not-found", "Order not found.");
    const progress = db.collection("deliveryProgress").doc(orderId);
    const event = db.collection("orderEvents").doc(orderId + "_COMMANDO_ARRIVED");
    const [trip, previous, arrival] = await tx.getAll(db.collection("trips").doc(order.tripId), progress, event);
    requireCondition(trip.data()?.ownerId === uid && uid !== order.requesterId,
      "permission-denied", "Only the Commando can update delivery progress.");
    requireCondition(["ACCEPTED", "READY_FOR_HANDOFF"].includes(order.status),
      "failed-precondition", "This order is no longer active.");
    if (previous.data()?.state === state) return {};
    tx.set(progress, { state, updatedAt: FieldValue.serverTimestamp() });
    if (state === "ARRIVED" && !arrival.exists) tx.create(event, {
      orderId, type: "COMMANDO_ARRIVED", recipientId: order.requesterId, occurredAt: FieldValue.serverTimestamp(),
    });
    return {};
  });
}
module.exports = { updateDeliveryProgress };
