// AI assistance: OpenAI Codex (#571). Exercise the exported Firebase handlers without calling Stripe.
const assert = require("node:assert/strict");
const { after, mock, test } = require("node:test");
const { deleteApp, getApp } = require("firebase-admin/app");
const problems = require("../src/order-problems");
const payouts = require("../src/order-payout");

const effects = [];
mock.method(problems, "resolveOrderProblem", async (_db, orderId) => { effects.push(["resolve", orderId]); });
mock.method(payouts, "createOrderPayout", () => ({
  async send(orderId) { effects.push(["send", orderId]); },
}));
const { sendPayoutOnDelivery, resumePayoutOnProblemResolution } = require("../src");
after(() => deleteApp(getApp()));

const snapshot = (status) => ({ data: () => status === undefined ? undefined : { status } });
const event = (before, after) => ({
  params: { orderId: "order" }, data: { before: snapshot(before), after: snapshot(after) },
});

test("delivery resolves eligible problems before sending a payout", async () => {
  assert.equal(sendPayoutOnDelivery.__endpoint.eventTrigger.eventFilterPathPatterns.document, "orders/{orderId}");
  await sendPayoutOnDelivery.run(event("READY_FOR_HANDOFF", "DELIVERED"));
  assert.deepEqual(effects.splice(0), [["resolve", "order"], ["send", "order"]]);
  for (const skipped of [event("DELIVERED", "DELIVERED"), event("ACCEPTED", undefined), {}]) {
    await sendPayoutOnDelivery.run(skipped);
  }
  assert.deepEqual(effects, []);
});

test("only an open-to-resolved problem transition resumes the payout", async () => {
  assert.equal(resumePayoutOnProblemResolution.__endpoint.eventTrigger.eventFilterPathPatterns.document, "orderProblems/{orderId}");
  for (const skipped of [event(undefined, "RESOLVED"), event("OPEN", undefined), event("OPEN", "OPEN"), {}]) {
    await resumePayoutOnProblemResolution.run(skipped);
  }
  assert.deepEqual(effects, []);
  await resumePayoutOnProblemResolution.run(event("OPEN", "RESOLVED"));
  assert.deepEqual(effects.splice(0), [["send", "order"]]);
});
