// AI assistance: OpenAI Codex. Firebase entry points for Stripe Connect issue #484.
const { initializeApp } = require("firebase-admin/app");
const { getFirestore } = require("firebase-admin/firestore");
const { defineSecret, defineString } = require("firebase-functions/params");
const { HttpsError, onCall, onRequest } = require("firebase-functions/v2/https");
const logger = require("firebase-functions/logger");
const { createPaymentService } = require("./payment-service");
const { createStripeProvider, verifyStripeEvent } = require("./stripe-provider");

initializeApp();

const stripeKey = defineSecret("STRIPE_TEST_SECRET_KEY");
const signingSecret = defineSecret("STRIPE_WEBHOOK_SECRET");
const onboardingReturn = defineString("STRIPE_ONBOARDING_RETURN_URL", { default: "" });
const onboardingRefresh = defineString("STRIPE_ONBOARDING_REFRESH_URL", { default: "" });
const cardConfiguration = defineString("STRIPE_CARD_PAYMENT_CONFIGURATION", { default: "" });
const twintConfiguration = defineString("STRIPE_TWINT_PAYMENT_CONFIGURATION", { default: "" });
const region = "europe-west6";

function service() {
  return createPaymentService({
    db: getFirestore(),
    provider: createStripeProvider(stripeKey.value(), {
      returnUrl: () => onboardingReturn.value(),
      refreshUrl: () => onboardingRefresh.value(),
    }, (type) => type === "card" ? cardConfiguration.value() : twintConfiguration.value()),
  });
}

function endpoint(handler) {
  return onCall({ region, secrets: [stripeKey] }, async (request) => {
    if (!request.auth?.uid) throw new HttpsError("unauthenticated", "Sign in to continue.");
    const { email, email_verified: emailVerified } = request.auth.token;
    // Match the campus eligibility rule used by the app and Firestore (#529).
    if (emailVerified !== true || typeof email !== "string" || !/^[^@\s]+@epfl\.ch$/i.test(email)) {
      throw new HttpsError("permission-denied", "Verify your EPFL email to continue.");
    }
    try {
      return await handler(service(), request.auth.uid, request.data, email);
    } catch (error) {
      if (error instanceof HttpsError) throw error;
      logger.warn("Stripe payment operation failed", { type: error.type, code: error.code });
      throw new HttpsError("unavailable", "Payment provider unavailable. Retry the same operation.");
    }
  });
}

exports.startStripeOnboarding = endpoint((payments, uid, _data, email) => payments.startOnboarding(uid, email));
exports.getStripeOnboardingStatus = endpoint((payments, uid) => payments.getOnboardingStatus(uid));
exports.startStripePayment = endpoint((payments, uid, data) => payments.startPayment(uid, data?.orderId, data?.method));
exports.getStripePaymentStatus = endpoint((payments, uid, data) => payments.getPaymentStatus(uid, data?.orderId));

function refundOrderId(data) {
  if (!data || Object.keys(data).length !== 1 || !Object.hasOwn(data, "orderId")) {
    throw new HttpsError("invalid-argument", "Only orderId is accepted for refunds.");
  }
  return data.orderId;
}
exports.startStripeRefund = endpoint((payments, uid, data) => payments.startRefund(uid, refundOrderId(data)));
exports.getStripeRefundStatus = endpoint((payments, uid, data) => payments.getRefundStatus(uid, refundOrderId(data)));
const refundEvents = new Set(["refund.created", "refund.updated", "refund.failed"]);

const paymentEvents = new Set([
  "payment_intent.succeeded",
  "payment_intent.payment_failed",
  "payment_intent.processing",
  "payment_intent.canceled",
]);

exports.stripePaymentWebhook = onRequest({ region, secrets: [stripeKey, signingSecret] }, async (request, response) => {
  if (request.method !== "POST") return response.sendStatus(405);
  let event;
  try {
    event = verifyStripeEvent(request.rawBody, request.get("Stripe-Signature"), signingSecret.value());
  } catch {
    return response.sendStatus(400);
  }
  if (event.livemode !== false || event.account || (!paymentEvents.has(event.type) && !refundEvents.has(event.type))) {
    return response.sendStatus(204);
  }
  try {
    const payments = service();
    if (refundEvents.has(event.type)) await payments.reconcileRefund(event.data.object);
    else await payments.reconcilePayment(event.data.object);
    return response.sendStatus(204);
  } catch (error) {
    logger.warn("Stripe webhook reconciliation failed", { eventId: event.id, code: error.code });
    return response.sendStatus(500);
  }
});

exports.stripeOnboardingReturn = onRequest({ region }, (request, response) => {
  if (request.method !== "GET") return response.sendStatus(405);
  return response.type("text/plain").send(
    "Return to the Command’o app to check your Stripe onboarding status or request a new link.",
  );
});
