// AI assistance: OpenAI Codex. Test the Stripe SDK signature boundary without credentials.
const assert = require("node:assert/strict");
const { test } = require("node:test");
const Stripe = require("stripe");
const { createStripeProvider, verifyStripeEvent } = require("../src/stripe-provider");

test("Stripe's signer accepts the original event body and rejects tampering", () => {
  const payload = JSON.stringify({ id: "evt_fixture", type: "payment_intent.succeeded" });
  const secret = "fixture-signing-secret";
  const signature = Stripe.webhooks.generateTestHeaderString({ payload, secret });
  assert.equal(verifyStripeEvent(Buffer.from(payload), signature, secret).id, "evt_fixture");
  assert.throws(() => verifyStripeEvent(Buffer.from(payload + " "), signature, secret));
});

test("the adapter rejects keys outside test mode", () => {
  assert.throws(() => createStripeProvider("sk_live_fixture", {}), { code: "failed-precondition" });
});
