// AI assistance: OpenAI Codex. #593 atomic progress, payment filtering and replay regressions.
// AI assistance: Claude Code; skipped items (#655); pending replacements (#675).
const assert = require("node:assert/strict");
const { randomUUID } = require("node:crypto");
const { before, after, test } = require("node:test");
const { initializeApp, deleteApp } = require("firebase-admin/app");
const { getFirestore } = require("firebase-admin/firestore");
const { setShoppingChecklistPurchased, hash } = require("../src/shopping-checklist");

let app, db;
before(() => {
  assert.match(process.env.FIRESTORE_EMULATOR_HOST ?? "", /^(localhost|127\.0\.0\.1):\d+$/);
  app = initializeApp({ projectId: "demo-commando" }); db = getFirestore(app);
});
after(async () => { if (app) await deleteApp(app); });

async function fixture(count = 2) {
  const tripId = randomUUID(), owner = randomUUID(), productId = "migros:milk";
  await db.doc("trips/" + tripId).set({ ownerId: owner, storeIds: ["migros"] });
  const orders = [];
  for (let index = 0; index < count; index++) {
    const id = randomUUID(), requesterId = randomUUID(); orders.push(id);
    await db.doc("orders/" + id).set({ tripId, requesterId, status: "ACCEPTED",
      items: [{ productId, name: "Milk", unitPriceCents: 150, quantity: 1 }] });
    await db.doc("payments/" + id).set({ orderId: id, requesterId, provider: "stripe",
      status: "CONFIRMED" });
  }
  const input = (operationId, purchased, expected, selected = orders) => ({ tripId, productId,
    purchased, operationId, lines: selected.map((orderId) =>
      ({ orderId, expectedVersion: expected })) });
  const apply = (data, uid = owner) => setShoppingChecklistPurchased(db, uid, data);
  const group = db.doc(`shoppingChecklists/${tripId}/lineGroups/${hash(productId)}`);
  return { tripId, owner, productId, orders, input, apply, group };
}

test("one two-write transaction updates every order line", async () => {
  const f = await fixture(); const operation = randomUUID();
  const result = await f.apply(f.input(operation, true, 0));
  assert.deepEqual(result.resultVersions, Object.fromEntries(f.orders.map((id) => [id, 1])));
  const group = (await f.group.get()).data();
  assert.equal(Object.keys(group.lines).length, 2);
  assert.equal(Object.values(group.lines).every((line) => line.purchased && line.version === 1), true);
  assert.equal((await db.doc(`shoppingChecklists/${f.tripId}/operations/${operation}`).get()).exists, true);
});

test("a replay after a later operation returns its receipt without reverting", async () => {
  const f = await fixture(1), first = randomUUID(), second = randomUUID();
  const original = await f.apply(f.input(first, true, 0));
  await f.apply(f.input(second, false, 1));
  assert.deepEqual(await f.apply(f.input(first, true, 0)), original);
  const line = Object.values((await f.group.get()).data().lines)[0];
  assert.equal(line.purchased, false); assert.equal(line.version, 2);
});

test("concurrent compare-and-set operations have one winner", async () => {
  const f = await fixture(1);
  const results = await Promise.allSettled([
    f.apply(f.input(randomUUID(), true, 0)), f.apply(f.input(randomUUID(), false, 0)),
  ]);
  assert.equal(results.filter((result) => result.status === "fulfilled").length, 1);
  assert.equal(results.find((result) => result.status === "rejected").reason.code, "aborted");
});

test("a late confirmed order is not added by replaying an older toggle", async () => {
  const f = await fixture(2), operation = randomUUID();
  await db.doc("payments/" + f.orders[1]).update({ status: "PENDING" });
  await f.apply(f.input(operation, true, 0, [f.orders[0]]));
  await f.apply(f.input(operation, true, 0, [f.orders[0]]));
  assert.equal(Object.keys((await f.group.get()).data().lines).length, 1);
  await db.doc("payments/" + f.orders[1]).update({ status: "CONFIRMED" });
  await f.apply({ ...f.input(randomUUID(), true, 0), lines: [
    { orderId: f.orders[0], expectedVersion: 1 },
    { orderId: f.orders[1], expectedVersion: 0 },
  ] });
  assert.equal(Object.keys((await f.group.get()).data().lines).length, 2);
});

test("rejects outsiders, simulated payments and skipped replacements", async () => {
  const f = await fixture(1), orderId = f.orders[0];
  await assert.rejects(f.apply(f.input(randomUUID(), true, 0), randomUUID()),
    { code: "permission-denied" });
  await db.doc("payments/" + orderId).update({ provider: "simulation" });
  await assert.rejects(f.apply(f.input(randomUUID(), true, 0)), { code: "failed-precondition" });
  await db.doc("payments/" + orderId).update({ provider: "stripe" });
  await db.doc(`orders/${orderId}/replacementProposals/${hash(f.productId)}`).set({
    productId: f.productId, response: "DECLINED",
  });
  await assert.rejects(f.apply(f.input(randomUUID(), true, 0)), { code: "failed-precondition" });
});

test("a pending replacement blocks the tick until the requester accepts it", async () => {
  const f = await fixture(1), orderId = f.orders[0];
  const proposal = db.doc(`orders/${orderId}/replacementProposals/${hash(f.productId)}`);
  await proposal.set({ productId: f.productId, response: "PENDING" });
  await assert.rejects(f.apply(f.input(randomUUID(), true, 0)), { code: "failed-precondition" });
  assert.equal((await f.group.get()).exists, false);
  await proposal.update({ response: "ACCEPTED" });
  assert.deepEqual((await f.apply(f.input(randomUUID(), true, 0))).resultVersions, { [orderId]: 1 });
});

test("a skipped item cannot be ticked", async () => {
  const f = await fixture(1), orderId = f.orders[0];
  await db.doc(`orders/${orderId}/skippedItems/${hash(f.productId)}`).set({
    productId: f.productId, skippedAt: new Date(),
  });
  await assert.rejects(f.apply(f.input(randomUUID(), true, 0)), { code: "failed-precondition" });
  assert.equal((await f.group.get()).exists, false);
});

test("an operation ID cannot be reused for another payload", async () => {
  const f = await fixture(1), operation = randomUUID();
  await f.apply(f.input(operation, true, 0));
  await assert.rejects(f.apply(f.input(operation, false, 0)), { code: "invalid-argument" });
});

test("a resend after a lost reply gets its receipt even if the order changed since", async () => {
  const f = await fixture(1), operation = randomUUID();
  const original = await f.apply(f.input(operation, true, 0));
  await db.doc("orders/" + f.orders[0]).update({ status: "CANCELLED" });
  assert.deepEqual(await f.apply(f.input(operation, true, 0)), original);
});

test("the owner keeps ticking after the trip is closed or completed", async () => {
  const f = await fixture(1);
  for (const [index, status] of ["IN_PROGRESS", "COMPLETED"].entries()) {
    await db.doc("trips/" + f.tripId).update({ status });
    await f.apply(f.input(randomUUID(), index === 0, index));
  }
  assert.equal(Object.values((await f.group.get()).data().lines)[0].version, 2);
});

test("rejects every ineligible line and malformed payload or stored progress", async () => {
  const line = (f) => ({ orderId: f.orders[0], expectedVersion: 0 });
  const set = (path, data) => (f) => db.doc(path(f)).update(data);
  const payment = (data) => set((f) => "payments/" + f.orders[0], data);
  const order = (data) => set((f) => "orders/" + f.orders[0], data);
  const replacement = (response) => (f) =>
    db.doc(`orders/${f.orders[0]}/replacementProposals/${hash(f.productId)}`)
      .set({ productId: f.productId, response });
  const stored = (lines) => (f) => f.group.set({ productId: f.productId, storeId: "migros",
    lines: typeof lines === "function" ? lines(f) : lines });
  const cases = [
    ["pending payment", "failed-precondition", payment({ status: "PENDING" })],
    ["failed payment", "failed-precondition", payment({ status: "FAILED" })],
    ["uncertain payment", "failed-precondition", payment({ status: "UNCERTAIN" })],
    ["payment for another order", "failed-precondition", payment({ orderId: randomUUID() })],
    ["payment by another requester", "failed-precondition", payment({ requesterId: randomUUID() })],
    ["order not accepted", "failed-precondition", order({ status: "READY_FOR_HANDOFF" })],
    ["order on another trip", "failed-precondition", order({ tripId: randomUUID() })],
    ["store not on the trip", "failed-precondition",
      (f) => db.doc("trips/" + f.tripId).update({ storeIds: ["coop"] })],
    ["pending replacement", "failed-precondition", replacement("PENDING")],
    ["extra payload field", "invalid-argument", null, (f, data) => ({ ...data, quantity: 1 })],
    ["extra line field", "invalid-argument", null,
      (f, data) => ({ ...data, lines: [{ ...line(f), quantity: 1 }] })],
    ["duplicate lines", "invalid-argument", null,
      (f, data) => ({ ...data, lines: [line(f), line(f)] })],
    ["malformed stored group", "data-loss", stored([])],
    ["malformed stored line", "data-loss", stored((f) => ({ [hash(f.orders[0] + "/" + f.productId)]:
      { orderId: f.orders[0], purchased: true, version: "1", lastOperationId: "op" } }))],
  ];
  for (const [name, code, arrange, payload = (_, data) => data] of cases) {
    const f = await fixture(1);
    if (arrange) await arrange(f);
    await assert.rejects(f.apply(payload(f, f.input(randomUUID(), true, 0))), { code }, name);
  }
});
