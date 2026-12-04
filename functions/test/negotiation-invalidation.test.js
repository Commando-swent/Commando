// AI assistance: OpenAI Codex. A trip edit invalidates an earlier handoff offer.
const assert = require("node:assert/strict");
const { randomUUID } = require("node:crypto");
const { before, after, test } = require("node:test");
const { initializeApp, deleteApp } = require("firebase-admin/app");
const { getFirestore, Timestamp } = require("firebase-admin/firestore");
const { negotiateOrder } = require("../src/order-negotiation");
let app, db;
before(() => {
  assert.match(process.env.FIRESTORE_EMULATOR_HOST ?? "", /^(localhost|127\.0\.0\.1):\d+$/);
  app = initializeApp({ projectId: "demo-commando" }); db = getFirestore(app);
});
after(async () => { if (app) await deleteApp(app); });
test("moving the trip after a counteroffer prevents accepting its outdated handoff", async () => {
  const orderId = randomUUID(), tripId = randomUUID(), owner = randomUUID(), requester = randomUUID();
  const trip = db.doc("trips/" + tripId), order = db.doc("orders/" + orderId);
  const atMillis = Date.now() + 7200000;
  await trip.set({ ownerId: owner, status: "PUBLISHED", scheduledAt: Timestamp.fromMillis(atMillis - 3600000),
    handoffLocation: { name: "EPFL" }, openOrderCount: 1 });
  await order.set({ tripId, requesterId: requester, status: "PENDING", commissionCents: 300,
    items: [{ productId: "milk", unitPriceCents: 200, quantity: 1 }] });
  await negotiateOrder(db, owner, { orderId, operationId: "offer", expectedRevision: 0,
    terms: { feeCents: 400, location: "EPFL", atMillis } }, "propose");
  await trip.update({ scheduledAt: Timestamp.fromMillis(atMillis + 3600000) });
  await assert.rejects(negotiateOrder(db, requester, { orderId, operationId: "accept", expectedRevision: 1,
    decision: "ACCEPT" }, "respond"), { code: "aborted" });
  assert.equal((await order.get()).data().status, "PENDING");
  assert.equal((await db.doc("orderOffers/" + orderId + "/operations/accept").get()).exists, false);
});
