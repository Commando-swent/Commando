// AI assistance: OpenAI Codex. Real Firestore transactions; never production.
const assert = require("node:assert/strict");
const { randomUUID } = require("node:crypto");
const { before, after, test } = require("node:test");
const { initializeApp, deleteApp } = require("firebase-admin/app");
const { getAuth } = require("firebase-admin/auth");
const { getFirestore } = require("firebase-admin/firestore");
const { updateDeliveryProgress } = require("../src/delivery-progress");
let app, db;
before(() => {
  assert.match(process.env.FIRESTORE_EMULATOR_HOST ?? "", /^(localhost|127\.0\.0\.1):\d+$/);
  app = initializeApp({ projectId: "demo-commando" }); db = getFirestore(app);
});
after(async () => { if (app) await deleteApp(app); });
async function fixture(status = "ACCEPTED") {
  const id = randomUUID(), tripId = randomUUID(), owner = randomUUID(), requester = randomUUID();
  await db.doc("trips/" + tripId).set({ ownerId: owner });
  await db.doc("orders/" + id).set({ tripId, requesterId: requester, status });
  return { id, owner, requester, update: (state, uid = owner) => updateDeliveryProgress(db, uid, { orderId: id, state }) };
}
for (const state of ["SHOPPING", "ON_THE_WAY", "ARRIVED", "DELAYED"]) test("persists " + state, async () => {
  const f = await fixture(); await f.update(state);
  const saved = (await db.doc("deliveryProgress/" + f.id).get()).data();
  assert.equal(saved.state, state); assert.ok(saved.updatedAt.toMillis() > 0);
});
test("arrival retries publish one immutable notification", async () => {
  const f = await fixture(); await Promise.all([f.update("ARRIVED"), f.update("ARRIVED")]);
  const event = db.doc(`orderEvents/${f.id}_COMMANDO_ARRIVED`);
  const first = (await event.get()).data();
  assert.equal(first.recipientId, f.requester);
  await f.update("DELAYED"); await f.update("ARRIVED");
  assert.ok(first.occurredAt.isEqual((await event.get()).data().occurredAt));
});
for (const actor of ["requester", "outsider"]) test("rejects " + actor + " writes", async () => {
  const f = await fixture();
  await assert.rejects(f.update("ARRIVED", actor === "requester" ? f.requester : randomUUID()), { code: "permission-denied" });
  assert.equal((await db.doc("deliveryProgress/" + f.id).get()).exists, false);
});
for (const status of ["PENDING", "CANCELLED", "REJECTED", "DELIVERED"]) test("rejects " + status, async () => {
  const f = await fixture(status); await assert.rejects(f.update("ARRIVED"), { code: "failed-precondition" });
});
test("rejects malformed state", async () => {
  const f = await fixture(); await assert.rejects(f.update("DELIVERED"), { code: "invalid-argument" });
});
test("rejects missing order", async () => {
  await assert.rejects(updateDeliveryProgress(db, "owner", { orderId: randomUUID(), state: "ARRIVED" }), { code: "not-found" });
});

async function client() {
  const response = await fetch(`http://${process.env.FIREBASE_AUTH_EMULATOR_HOST}/identitytoolkit.googleapis.com/v1/accounts:signUp?key=local`, {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ returnSecureToken: true }),
  });
  assert.equal(response.status, 200); return response.json();
}
function request(path, token, method = "GET") {
  return fetch(`http://${process.env.FIRESTORE_EMULATOR_HOST}/v1/projects/demo-commando/databases/(default)/documents/${path}`, {
    method, headers: { ...(token ? { Authorization: "Bearer " + token } : {}), "Content-Type": "application/json" },
    ...(method === "PATCH" ? { body: JSON.stringify({ fields: { state: { stringValue: "ARRIVED" } } }) } : {}),
  });
}
test("rules allow participant reads and deny outsiders and unauthenticated users", async () => {
  const owner = await client(), requester = await client(), stranger = await client();
  const f = await fixture(); const order = db.doc("orders/" + f.id);
  await db.doc("trips/" + (await order.get()).data().tripId).update({ ownerId: owner.localId });
  await order.update({ requesterId: requester.localId });
  await updateDeliveryProgress(db, owner.localId, { orderId: f.id, state: "ARRIVED" });
  for (const actor of [owner, requester]) assert.equal((await request("deliveryProgress/" + f.id, actor.idToken)).status, 200);
  for (const token of [stranger.idToken, null]) assert.equal((await request("deliveryProgress/" + f.id, token)).status, 403);
});
test("rules deny direct client delivery writes including the owner", async () => {
  const owner = await client(); const f = await fixture(); const order = (await db.doc("orders/" + f.id).get()).data();
  await db.doc("trips/" + order.tripId).update({ ownerId: owner.localId });
  assert.equal((await request("deliveryProgress/" + f.id, owner.idToken, "PATCH")).status, 403);
});

test("signed-out callers cannot update delivery", async () => {
  await assert.rejects(updateDeliveryProgress(db, null, { orderId: randomUUID(), state: "ARRIVED" }), { code: "unauthenticated" });
});

// Claude Code: the exported callable, not the helper, enforces the verified-campus boundary.
test("callable requires a verified EPFL trip owner", async () => {
  const functionsHost = process.env.FUNCTIONS_EMULATOR_HOST;
  const authHost = process.env.FIREBASE_AUTH_EMULATOR_HOST;
  assert.match(functionsHost ?? "", /^(127\.0\.0\.1|localhost):\d+$/);
  assert.match(authHost ?? "", /^(127\.0\.0\.1|localhost):\d+$/);
  const invoke = (token, data) => fetch(`http://${functionsHost}/demo-commando/europe-west6/updateDeliveryProgress`, {
    method: "POST",
    headers: { ...(token && { Authorization: "Bearer " + token }), "Content-Type": "application/json" },
    body: JSON.stringify({ data }),
  });
  async function account(domain, emailVerified) {
    const email = randomUUID() + "@" + domain, password = randomUUID();
    const { uid } = await getAuth(app).createUser({ email, password, emailVerified });
    const response = await fetch(`http://${authHost}/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=local`, {
      method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email, password, returnSecureToken: true }),
    });
    assert.equal(response.status, 200);
    return { uid, idToken: (await response.json()).idToken };
  }
  const owner = await account("epfl.ch", true), requester = await account("epfl.ch", true);
  const unverified = await account("epfl.ch", false), offCampus = await account("example.test", true);
  const orderId = randomUUID(), tripId = randomUUID();
  await db.doc("trips/" + tripId).set({ ownerId: owner.uid });
  await db.doc("orders/" + orderId).set({ tripId, requesterId: requester.uid, status: "ACCEPTED" });
  const data = { orderId, state: "ARRIVED" };
  const progress = db.doc("deliveryProgress/" + orderId);
  assert.equal((await invoke(undefined, data)).status, 401);
  for (const caller of [unverified, offCampus, requester]) {
    assert.equal((await invoke(caller.idToken, data)).status, 403);
  }
  assert.equal((await progress.get()).exists, false);
  assert.equal((await invoke(owner.idToken, data)).status, 200);
  assert.equal((await progress.get()).data().state, "ARRIVED");
});
