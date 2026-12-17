// AI assistance: Claude Code. Offer decisions notify the participant whose offer was decided (#681).
const assert = require("node:assert/strict");
const { randomUUID } = require("node:crypto");
const { before, after, test } = require("node:test");
const { initializeApp, deleteApp } = require("firebase-admin/app");
const { getFirestore, Timestamp } = require("firebase-admin/firestore");
const { negotiateOrder } = require("../src/order-negotiation");
let app, db;
before(() => {
  assert.match(process.env.FIRESTORE_EMULATOR_HOST ?? "", /^(localhost|127\.0\.0\.1):\d+$/);
  app = initializeApp({ projectId: "demo-commando" }, "negotiation-events"); db = getFirestore(app);
});
after(async () => { if (app) await deleteApp(app); });

async function pendingOrder() {
  const orderId = randomUUID(), tripId = randomUUID(), owner = randomUUID(), requester = randomUUID();
  const atMillis = Date.now() + 7200000;
  await db.doc("trips/" + tripId).set({ ownerId: owner, status: "PUBLISHED",
    scheduledAt: Timestamp.fromMillis(atMillis - 3600000), handoffLocation: { name: "EPFL" }, openOrderCount: 1 });
  await db.doc("orders/" + orderId).set({ tripId, requesterId: requester, status: "PENDING", commissionCents: 300,
    items: [{ productId: "milk", unitPriceCents: 200, quantity: 1 }] });
  return { orderId, owner, requester, atMillis };
}

const decide = (uid, orderId, expectedRevision, decision) =>
  negotiateOrder(db, uid, { orderId, operationId: randomUUID(), expectedRevision, decision }, "respond");

async function onlyEvent(orderId, type) {
  const events = await db.collection("orderEvents").where("orderId", "==", orderId).get();
  assert.deepEqual(events.docs.map((doc) => doc.id), [orderId + "_" + type]);
  return events.docs[0].data();
}

test("rejecting the requester's order notifies the requester once", async () => {
  const { orderId, owner, requester } = await pendingOrder();
  await decide(owner, orderId, 0, "REJECT");
  assert.equal((await onlyEvent(orderId, "ORDER_REJECTED")).recipientId, requester);
});

test("rejecting the Commando's counteroffer notifies the Commando, not the requester", async () => {
  const { orderId, owner, requester, atMillis } = await pendingOrder();
  await negotiateOrder(db, owner, { orderId, operationId: randomUUID(), expectedRevision: 0,
    terms: { feeCents: 400, location: "EPFL", atMillis } }, "propose");
  await decide(requester, orderId, 1, "REJECT");
  const event = await onlyEvent(orderId, "ORDER_REJECTED");
  assert.equal(event.recipientId, owner);
  assert.equal((await db.doc("orders/" + orderId).get()).data().status, "REJECTED");
});
