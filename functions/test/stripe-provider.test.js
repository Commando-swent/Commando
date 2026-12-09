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

test("Stripe adapter maps beneficiaries, enabled methods and operation identity", async () => {
  const calls = [];
  const record = (operation, response) => (...args) => {
    calls.push([operation, ...args]);
    return response;
  };
  let config = null;
  const refund = { id: "re_1", metadata: { commandoOperationId: "refund-op" } };
  const stripe = {
    v2: { core: { accounts: { create: record("account", { id: "acct_1" }) },
      accountLinks: { create: record("link", { url: "https://stripe.example/onboarding" }) } } },
    accounts: { retrieve: record("beneficiary", { details_submitted: true, requirements: { past_due: ["id"] },
      capabilities: { transfers: "active" }, payouts_enabled: true }) },
    paymentMethodConfigurations: { retrieve: record("config", { active: true, card: { available: true } }) },
    paymentIntents: { create: record("pay", { id: "pi_1" }), cancel: record("cancel", { status: "canceled" }),
      retrieve: record("retrieve-payment", { id: "pi_1" }) },
    refunds: { create: record("refund", refund), retrieve: record("retrieve-refund", refund),
      list: record("refunds", [refund]) },
  };
  let returnUrl = "http://example.test/return";
  const provider = createStripeProvider("sk_test_fixture", {
    returnUrl: () => returnUrl, refreshUrl: () => "https://example.test/refresh",
  }, () => config, () => stripe);
  assert.equal(await provider.createBeneficiary("op", "seller@example.test"), "acct_1");
  assert.deepEqual(await provider.getBeneficiary("acct_1"), {
    detailsSubmitted: true, informationRequired: true, transfersEnabled: true, payoutsEnabled: true,
  });
  await assert.rejects(provider.createOnboardingLink("acct_1"), { code: "failed-precondition" });
  returnUrl = "https://example.test/return";
  assert.equal(await provider.createOnboardingLink("acct_1"), "https://stripe.example/onboarding");
  assert.equal(await provider.isPaymentMethodEnabled("twint"), false);
  assert.throws(() => provider.getPaymentConfiguration("card"), { code: "failed-precondition" });
  config = "pmc_fixture";
  assert.equal(await provider.isPaymentMethodEnabled("card"), true);
  assert.equal(await provider.isPaymentMethodEnabled("twint"), false);
  await provider.createPayment("order", { amountCents: 1250, operationId: "pay-op", accountId: "acct_1" }, "card");
  await provider.cancelPayment("pi_1", "pay-op");
  assert.deepEqual(await provider.getPayment("pi_1"), { id: "pi_1" });
  await provider.createRefund("order", { intentId: "pi_1", amountCents: 250,
    operationId: "refund-op", paymentOperationId: "pay-op" });
  assert.equal(await provider.getRefund("re_1"), refund);
  assert.equal(await provider.findRefund("pi_1", "refund-op"), refund);
  assert.equal(await provider.findRefund("pi_1", "unrelated"), null);
  assert.deepEqual(calls.find(([name]) => name === "pay").slice(1), [{
    amount: 1250, currency: "chf", automatic_payment_methods: { enabled: true },
    payment_method_configuration: config, transfer_group: "commando-pay-op",
    metadata: { commandoOrderId: "order", commandoOperationId: "pay-op", commandoAccountId: "acct_1" },
  }, { idempotencyKey: "commando-payment-pay-op" }]);
  assert.deepEqual(calls.find(([name]) => name === "cancel"),
    ["cancel", "pi_1", {}, { idempotencyKey: "commando-cancel-payment-pay-op" }]);
  assert.deepEqual(calls.find(([name]) => name === "refund").slice(1), [{
    payment_intent: "pi_1", amount: 250,
    metadata: { commandoOrderId: "order", commandoOperationId: "refund-op", commandoPaymentOperationId: "pay-op" },
  }, { idempotencyKey: "commando-refund-refund-op" }]);
});

test("the payout uses the source charge and reconciles only the exact sandbox operation", async () => {
  const operation = { operationId: "payout-op", paymentOperationId: "pay-op",
    amountCents: 975, accountId: "acct_1", chargeId: "ch_1" };
  const transfer = { id: "tr_1", metadata: { commandoOrderId: "order",
    commandoOperationId: operation.operationId } };
  const intent = { id: "pi_1", metadata: { commandoOrderId: "order",
    commandoOperationId: operation.paymentOperationId } };
  const stripe = {
    paymentIntents: { list(filter) {
      assert.deepEqual(filter, { created: { gte: 40 }, limit: 100 });
      return [{ ...intent, metadata: {} }, intent];
    } },
    transfers: {
      list(filter) {
        assert.deepEqual(filter, { transfer_group: "commando-pay-op", limit: 100 });
        return [{ ...transfer, metadata: {} }, transfer];
      },
      create(params, options) {
        assert.deepEqual(params, { amount: 975, currency: "chf", destination: "acct_1",
          source_transaction: "ch_1", transfer_group: "commando-pay-op", metadata: transfer.metadata });
        assert.deepEqual(options, { idempotencyKey: "commando-transfer-payout-op" });
        return transfer;
      },
    },
  };
  const provider = createStripeProvider("sk_test_fixture", {}, undefined, () => stripe);
  assert.equal(await provider.findPayment("order", { operationId: "pay-op", reservedAt: 100000 }), intent);
  assert.equal(await provider.findPayment("other", { operationId: "pay-op", reservedAt: 100000 }), null);
  assert.equal(await provider.createTransfer("order", operation), transfer);
  assert.equal(await provider.findTransfer("order", operation), transfer);
  assert.equal(await provider.findTransfer("other", operation), null);
});
