// AI assistance: Claude Code. Stripe stand-in for the demo emulator payment journey only.
const { createHash } = require("node:crypto");
const { HttpsError } = require("firebase-functions/v2/https");
const { currency } = require("./payment-contract");

/** Admin-only: Firestore rules deny every client read and write outside the listed collections. */
const intentCollection = "emulatorStripePaymentIntents";

/**
 * Only the Functions emulator of a demo project that opted in may replace Stripe. Deployed functions
 * never run in the emulator, and `.env.local` is never deployed.
 */
function usesEmulatorStripe(env = process.env) {
  return env.FUNCTIONS_EMULATOR === "true" && (env.GCLOUD_PROJECT ?? "").startsWith("demo-") &&
    env.COMMANDO_EMULATOR_STRIPE === "true";
}

/** Like a Stripe idempotency key: the same operation always names the same object. */
function stableId(prefix, operationId) {
  return prefix + createHash("sha256").update(operationId).digest("hex").slice(0, 24);
}

/**
 * Keeps the intents in the emulator's Firestore, because the emulator may run each function in its
 * own process. A test confirms an intent as Stripe would: it marks it succeeded, then posts the
 * signed webhook. Refunds, transfers and onboarding links are not simulated, so they fail.
 */
function createEmulatorStripeProvider(db, env = process.env) {
  if (!usesEmulatorStripe(env)) {
    throw new HttpsError("failed-precondition", "The Stripe stand-in only runs in a demo emulator.");
  }
  const intents = db.collection(intentCollection);

  async function createPayment(orderId, reservation, stripeType) {
    const id = stableId("pi_", reservation.operationId);
    const intent = {
      id, object: "payment_intent", amount: reservation.amountCents, amount_received: 0, currency,
      livemode: false, status: "requires_payment_method", client_secret: id + "_secret_emulator",
      payment_method_types: [stripeType],
      metadata: {
        commandoOrderId: orderId,
        commandoOperationId: reservation.operationId,
        commandoAccountId: reservation.accountId,
      },
    };
    return db.runTransaction(async (tx) => {
      const existing = await tx.get(intents.doc(id));
      if (existing.exists) return existing.data();
      tx.create(intents.doc(id), intent);
      return intent;
    });
  }

  async function getPayment(id) {
    const intent = (await intents.doc(id).get()).data();
    if (!intent) throw new Error("No such payment_intent: " + id);
    return intent;
  }

  return {
    createBeneficiary: async (operationId) => stableId("acct_", operationId),
    // Accounts created here have already completed onboarding.
    getBeneficiary: async () => ({
      detailsSubmitted: true, informationRequired: false, transfersEnabled: true, payoutsEnabled: true,
    }),
    getPaymentConfiguration: (stripeType) => "pmc_emulator" + stripeType,
    isPaymentMethodEnabled: async (stripeType) => stripeType === "card",
    createPayment,
    getPayment,
  };
}

module.exports = { createEmulatorStripeProvider, usesEmulatorStripe, intentCollection };
