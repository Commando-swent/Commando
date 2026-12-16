// AI assistance: OpenAI Codex. Firestore emulator transactions and payout reservation races.
const assert = require("node:assert/strict");
const { randomUUID } = require("node:crypto");
const { before, after, test } = require("node:test");
const { initializeApp, deleteApp } = require("firebase-admin/app");
const { getFirestore, Timestamp } = require("firebase-admin/firestore");
const { reportOrderProblem, resolveOrderProblem, requireProblemResolved } = require("../src/order-problems");
let app, db;
before(() => {
  assert.match(process.env.FIRESTORE_EMULATOR_HOST ?? "", /^(localhost|127\.0\.0\.1):\d+$/);
  app = initializeApp({ projectId: "demo-commando" }); db = getFirestore(app);
});
after(async () => { if (app) await deleteApp(app); });
async function fixture() {
  const id = randomUUID(), tripId = randomUUID(), owner = randomUUID(), requester = randomUUID();
  await db.doc("trips/" + tripId).set({ ownerId: owner });
  const order = db.doc("orders/" + id), report = db.doc("orderProblems/" + id);
  await order.set({ tripId, requesterId: requester, status: "READY_FOR_HANDOFF" });
  const submit = (uid = requester) => reportOrderProblem(db, uid, { orderId: id, type: "NO_SHOW", description: "Nobody here" });
  const payout = () => db.runTransaction(async (tx) => {
    await requireProblemResolved(tx, db, id); tx.create(db.doc("orderPayouts/" + id), { status: "PENDING" });
  });
  return { id, owner, requester, order, report, submit, payout };
}
test("both participants report and atomically notify the other", async () => {
  for (const ownerReports of [false, true]) {
    const f = await fixture(); await f.submit(ownerReports ? f.owner : f.requester);
    assert.equal((await f.report.get()).data().status, "OPEN");
    const event = (await db.doc(`orderEvents/${f.id}_ORDER_PROBLEM`).get()).data();
    assert.equal(event.recipientId, ownerReports ? f.requester : f.owner);
  }
});
test("duplicate reports preserve the original evidence", async () => {
  const f = await fixture(); await f.submit(); const original = (await f.report.get()).data();
  await f.submit(f.owner); assert.deepEqual((await f.report.get()).data(), original);
});
test("outsiders cannot report", async () => {
  const f = await fixture(); await assert.rejects(f.submit(randomUUID()), { code: "permission-denied" });
});
test("open report blocks payout without creating any refund", async () => {
  const f = await fixture(); await f.submit(); await assert.rejects(f.payout(), { code: "failed-precondition" });
  assert.equal((await db.doc("refunds/" + f.id).get()).exists, false);
});
test("receipt confirmation resolves and releases the payout guard", async () => {
  const f = await fixture(); await f.submit(); await f.order.update({ status: "DELIVERED" });
  await resolveOrderProblem(db, f.id); await f.payout();
  assert.equal((await f.report.get()).data().resolution, "RECEIPT_CONFIRMED");
});
for (const status of ["PENDING", "UNCERTAIN", "FAILED"]) test(status + " refund cannot resolve", async () => {
  const f = await fixture(); await f.submit();
  await db.doc("payments/" + f.id).set({ provider: "stripe" });
  await db.doc("refunds/" + f.id).set({ status, amountCents: 100, updatedAt: Timestamp.now() });
  await resolveOrderProblem(db, f.id); assert.equal((await f.report.get()).data().status, "OPEN");
});
test("confirmed subsequent partial refund resolves once", async () => {
  const f = await fixture(); await f.submit();
  await db.doc("orderSettlements/" + f.id).set({ status: "CONFIRMED", refundedCents: 100, updatedAt: Timestamp.now() });
  await resolveOrderProblem(db, f.id); const original = (await f.report.get()).data();
  await resolveOrderProblem(db, f.id); assert.deepEqual((await f.report.get()).data(), original);
  assert.equal(original.status, "RESOLVED");
});
test("an old refund does not resolve a later report", async () => {
  const f = await fixture(); await f.submit();
  // A Stripe payment makes the refund otherwise valid, so only its old timestamp keeps the report open.
  await db.doc("payments/" + f.id).set({ provider: "stripe" });
  await db.doc("refunds/" + f.id).set({ status: "CONFIRMED", amountCents: 100, updatedAt: Timestamp.fromMillis(1) });
  await resolveOrderProblem(db, f.id); assert.equal((await f.report.get()).data().status, "OPEN");
});
test("orders without an open report are skipped without a transaction", async () => {
  const f = await fixture(); await f.order.update({ status: "DELIVERED" });
  await resolveOrderProblem(db, f.id); assert.equal((await f.report.get()).exists, false);
  await f.order.update({ status: "READY_FOR_HANDOFF" }); await f.submit();
  await f.order.update({ status: "DELIVERED" }); await resolveOrderProblem(db, f.id);
  const resolved = (await f.report.get()).data(); await resolveOrderProblem(db, f.id);
  assert.deepEqual((await f.report.get()).data(), resolved);
});
for (const refundedBeforeReport of [false, true])
test(`cancellation resolves the report (refunded before report: ${refundedBeforeReport})`, async () => {
  const f = await fixture(); await f.order.update({ status: "ACCEPTED" }); await f.submit();
  if (refundedBeforeReport) {
    await db.doc("payments/" + f.id).set({ provider: "stripe" });
    await db.doc("refunds/" + f.id).set({ status: "CONFIRMED", amountCents: 100, updatedAt: Timestamp.fromMillis(1) });
  }
  await f.order.update({ status: "CANCELLED" }); await resolveOrderProblem(db, f.id);
  const report = (await f.report.get()).data();
  assert.equal(report.status, "RESOLVED"); assert.equal(report.resolution, "ORDER_CANCELLED");
});
for (const status of ["PENDING", "REJECTED", "CANCELLED", "DELIVERED"]) test(status + " orders cannot be reported", async () => {
  const f = await fixture(); await f.order.update({ status });
  await assert.rejects(f.submit(), { code: "failed-precondition" }); assert.equal((await f.report.get()).exists, false);
});
test("concurrent report and payout cannot both reserve", async () => {
  const f = await fixture(); const results = await Promise.allSettled([f.submit(), f.payout()]);
  assert.equal(results.filter((r) => r.status === "fulfilled").length, 1);
});
for (const description of ["", "x".repeat(501)]) test("rejects invalid description length " + description.length, async () => {
  const f = await fixture(); await assert.rejects(reportOrderProblem(db, f.requester, { orderId: f.id, type: "OTHER", description }), { code: "invalid-argument" });
});

test("a confirmed provider cancellation refund resolves the report", async () => {
  const f = await fixture(); await f.submit(); await db.doc("payments/" + f.id).set({ provider: "stripe" });
  await db.doc("refunds/" + f.id).set({ status: "CONFIRMED", amountCents: 100, updatedAt: Timestamp.now() });
  await resolveOrderProblem(db, f.id); assert.equal((await f.report.get()).data().status, "RESOLVED");
});
