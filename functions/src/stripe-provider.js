// AI assistance: OpenAI Codex. Stripe test-mode adapter for issue #484.
const Stripe = require("stripe");
const { HttpsError } = require("firebase-functions/v2/https");
const { currency } = require("./payment-contract");

/** Keeps all Stripe credentials and account/intent operations in the trusted backend. */
function createStripeProvider(secretKey, onboardingUrls, paymentConfiguration = () => null,
  createClient = (key) => new Stripe(key, { maxNetworkRetries: 2 })) {
  if (!/^(sk|rk)_test_/.test(secretKey ?? "")) {
    throw new HttpsError("failed-precondition", "A Stripe sandbox key is required.");
  }
  const stripe = createClient(secretKey);

  async function createBeneficiary(operationId, contactEmail) {
    const account = await stripe.v2.core.accounts.create({
      identity: { country: "ch" },
      contact_email: contactEmail,
      dashboard: "express",
      defaults: {
        responsibilities: { fees_collector: "application", losses_collector: "application" },
      },
      configuration: {
        recipient: { capabilities: { stripe_balance: { stripe_transfers: { requested: true } } } },
      },
      metadata: { commandoOperationId: operationId },
    }, { idempotencyKey: "commando-beneficiary-v2-" + operationId });
    return account.id;
  }

  async function getBeneficiary(accountId) {
    // Stripe projects Accounts v2 into its v1 shape, which exposes the payout and submission flags.
    const account = await stripe.accounts.retrieve(accountId);
    return {
      detailsSubmitted: account.details_submitted === true,
      informationRequired: (account.requirements?.currently_due?.length ?? 0) > 0 ||
        (account.requirements?.past_due?.length ?? 0) > 0,
      transfersEnabled: account.capabilities?.transfers === "active",
      payoutsEnabled: account.payouts_enabled === true,
    };
  }

  async function createOnboardingLink(accountId) {
    const returnUrl = onboardingUrls.returnUrl();
    const refreshUrl = onboardingUrls.refreshUrl();
    for (const url of [returnUrl, refreshUrl]) {
      if (!URL.canParse(url) || new URL(url).protocol !== "https:") {
        throw new HttpsError("failed-precondition", "Stripe onboarding requires configured HTTPS URLs.");
      }
    }
    const link = await stripe.v2.core.accountLinks.create({
      account: accountId,
      use_case: {
        type: "account_onboarding",
        account_onboarding: { return_url: returnUrl, refresh_url: refreshUrl },
      },
    });
    return link.url;
  }

  function getPaymentConfiguration(stripeType) {
    const configurationId = paymentConfiguration(stripeType);
    if (typeof configurationId !== "string" || !/^pmc_[A-Za-z0-9]+$/.test(configurationId)) {
      throw new HttpsError("failed-precondition", "This payment method is not configured in Stripe.");
    }
    return configurationId;
  }

  async function isPaymentMethodEnabled(stripeType) {
    const id = paymentConfiguration(stripeType);
    if (!/^pmc_[A-Za-z0-9]+$/.test(id ?? "")) return false;
    const config = await stripe.paymentMethodConfigurations.retrieve(id);
    return config.active === true && config[stripeType]?.available === true;
  }

  function createPayment(orderId, reservation, stripeType) {
    return stripe.paymentIntents.create({
      amount: reservation.amountCents,
      currency,
      automatic_payment_methods: { enabled: true },
      payment_method_configuration: reservation.paymentConfiguration ?? getPaymentConfiguration(stripeType),
      transfer_group: "commando-" + reservation.operationId,
      metadata: {
        commandoOrderId: orderId,
        commandoOperationId: reservation.operationId,
        commandoAccountId: reservation.accountId,
      },
    }, { idempotencyKey: "commando-payment-" + reservation.operationId });
  }

  function createRefund(orderId, operation) {
    return stripe.refunds.create({ payment_intent: operation.intentId, amount: operation.amountCents,
      metadata: { commandoOrderId: orderId, commandoOperationId: operation.operationId,
        commandoPaymentOperationId: operation.paymentOperationId } },
      { idempotencyKey: "commando-refund-" + operation.operationId });
  }

  async function findRefund(intentId, operationId) {
    for await (const refund of stripe.refunds.list({ payment_intent: intentId, limit: 100 })) {
      if (refund.metadata?.commandoOperationId === operationId) return refund;
    }
    return null;
  }

  async function findPayment(orderId, reservation) {
    for await (const intent of stripe.paymentIntents.list({
      created: { gte: Math.floor(reservation.reservedAt / 1000) - 60 }, limit: 100,
    })) {
      if (intent.metadata?.commandoOrderId === orderId &&
          intent.metadata?.commandoOperationId === reservation.operationId) return intent;
    }
    return null;
  }

  function createTransfer(orderId, operation) {
    return stripe.transfers.create({
      amount: operation.amountCents,
      currency,
      destination: operation.accountId,
      source_transaction: operation.chargeId,
      transfer_group: "commando-" + operation.paymentOperationId,
      metadata: { commandoOrderId: orderId, commandoOperationId: operation.operationId },
    }, { idempotencyKey: "commando-transfer-" + operation.operationId });
  }

  async function findTransfer(orderId, operation) {
    for await (const transfer of stripe.transfers.list({
      transfer_group: "commando-" + operation.paymentOperationId, limit: 100,
    })) {
      if (transfer.metadata?.commandoOrderId === orderId &&
          transfer.metadata?.commandoOperationId === operation.operationId) return transfer;
    }
    return null;
  }

  return {
    findPayment, createTransfer, findTransfer,
    createRefund, findRefund, getRefund: (id) => stripe.refunds.retrieve(id),
    createBeneficiary, getBeneficiary, createOnboardingLink, getPaymentConfiguration, isPaymentMethodEnabled, createPayment,
    getCharge: (id) => stripe.charges.retrieve(id),
    getPayment: (id) => stripe.paymentIntents.retrieve(id),
    cancelPayment: (id, operationId) => stripe.paymentIntents.cancel(id, {},
      { idempotencyKey: "commando-cancel-payment-" + operationId }),
  };
}

/** Uses the raw Firebase request body because Stripe signs the exact transmitted bytes. */
function verifyStripeEvent(rawBody, signature, webhookSecret) {
  return Stripe.webhooks.constructEvent(rawBody, signature, webhookSecret);
}

module.exports = { createStripeProvider, verifyStripeEvent };
