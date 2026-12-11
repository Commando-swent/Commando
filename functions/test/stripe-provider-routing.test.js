// AI assistance: OpenAI Codex. Verify provider selection after integrating the payout handlers.
const assert = require("node:assert/strict");
const { after, mock, test } = require("node:test");
const { deleteApp, getApp } = require("firebase-admin/app");
const providers = require("../src/stripe-provider");
const emulator = require("../src/emulator-stripe-provider");
const payments = require("../src/payment-service");
const payouts = require("../src/order-payout");
const problems = require("../src/order-problems");

const real = { source: "stripe" };
const simulated = { source: "emulator" };
mock.method(providers, "createStripeProvider", () => real);
mock.method(emulator, "createEmulatorStripeProvider", () => simulated);
mock.method(payments, "createPaymentService", ({ provider }) => ({
  startOnboarding: async () => provider.source,
}));
mock.method(payouts, "createOrderPayout", ({ getProvider }) => ({
  send: async () => getProvider().source,
}));
mock.method(problems, "resolveOrderProblem", async () => {});
const handlers = require("../src");
after(() => deleteApp(getApp()));

test("checkout and payout handlers share the demo-only provider guard", async () => {
  const keys = ["FUNCTIONS_EMULATOR", "GCLOUD_PROJECT", "COMMANDO_EMULATOR_STRIPE", "STRIPE_TEST_SECRET_KEY"];
  const saved = Object.fromEntries(keys.map((key) => [key, process.env[key]]));
  try {
    process.env.STRIPE_TEST_SECRET_KEY = "sk_test_routing_fixture";
    for (const [runningEmulator, project, optedIn, expected] of [
      ["true", "demo-commando", "true", "emulator"],
      ["false", "demo-commando", "true", "stripe"],
      ["true", "command-o", "true", "stripe"],
      ["true", "demo-commando", "false", "stripe"],
    ]) {
      Object.assign(process.env, { FUNCTIONS_EMULATOR: runningEmulator,
        GCLOUD_PROJECT: project, COMMANDO_EMULATOR_STRIPE: optedIn });
      const previousRealCalls = providers.createStripeProvider.mock.callCount();
      const previousEmulatorCalls = emulator.createEmulatorStripeProvider.mock.callCount();
      assert.equal(await handlers.startStripeOnboarding.run({
        auth: { uid: "requester", token: { email: "requester@epfl.ch", email_verified: true } },
        data: {},
      }), expected);
      await handlers.sendPayoutOnDelivery.run({
        params: { orderId: "order" },
        data: { before: { data: () => ({ status: "READY_FOR_HANDOFF" }) },
          after: { data: () => ({ status: "DELIVERED" }) } },
      });
      await handlers.resumePayoutOnProblemResolution.run({
        params: { orderId: "order" },
        data: { before: { data: () => ({ status: "OPEN" }) },
          after: { data: () => ({ status: "RESOLVED" }) } },
      });
      assert.equal(providers.createStripeProvider.mock.callCount() - previousRealCalls,
        expected === "stripe" ? 3 : 0);
      assert.equal(emulator.createEmulatorStripeProvider.mock.callCount() - previousEmulatorCalls,
        expected === "emulator" ? 3 : 0);
    }
  } finally {
    for (const key of keys) {
      if (saved[key] === undefined) delete process.env[key];
      else process.env[key] = saved[key];
    }
  }
});
