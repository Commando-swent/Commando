// AI assistance: OpenAI Codex. Firebase entry points for Stripe Connect issue #484.
const { initializeApp } = require("firebase-admin/app");
const { getFirestore } = require("firebase-admin/firestore");
const { defineSecret, defineString } = require("firebase-functions/params");
const { HttpsError, onCall, onRequest } = require("firebase-functions/v2/https");
const logger = require("firebase-functions/logger");
const { onDocumentWritten } = require("firebase-functions/v2/firestore");
const { reportOrderProblem, resolveOrderProblem } = require("./order-problems");
const { updateDeliveryProgress } = require("./delivery-progress");
const { negotiateOrder } = require("./order-negotiation");
const { expireUnpaidOrder } = require("./order-expiry");
const { createOrderPayout } = require("./order-payout");
const { createPaymentService } = require("./payment-service");
const { createStripeProvider, verifyStripeEvent } = require("./stripe-provider");
const { createEmulatorStripeProvider, usesEmulatorStripe } = require("./emulator-stripe-provider");
const { setShoppingChecklistPurchased } = require("./shopping-checklist");

initializeApp();

const stripeKey = defineSecret("STRIPE_TEST_SECRET_KEY");
const signingSecret = defineSecret("STRIPE_WEBHOOK_SECRET");
const onboardingReturn = defineString("STRIPE_ONBOARDING_RETURN_URL", { default: "" });
const onboardingRefresh = defineString("STRIPE_ONBOARDING_REFRESH_URL", { default: "" });
const cardConfiguration = defineString("STRIPE_CARD_PAYMENT_CONFIGURATION", { default: "" });
const twintConfiguration = defineString("STRIPE_TWINT_PAYMENT_CONFIGURATION", { default: "" });
const publishableKey = defineString("STRIPE_TEST_PUBLISHABLE_KEY", { default: "" });
const region = "europe-west6";

function stripeProvider() {
  // Share the guarded demo-only provider across checkout and payout handlers.
  if (usesEmulatorStripe()) return createEmulatorStripeProvider(getFirestore());
  return createStripeProvider(stripeKey.value(), {
    returnUrl: () => onboardingReturn.value(),
    refreshUrl: () => onboardingRefresh.value(),
  }, (type) => type === "card" ? cardConfiguration.value() : twintConfiguration.value());
}

function service() {
  return createPaymentService({ db: getFirestore(), provider: stripeProvider() });
}

function payout(orderId) {
  return createOrderPayout({ db: getFirestore(), getProvider: stripeProvider }).send(orderId);
}

exports.sendPayoutOnDelivery = onDocumentWritten({
  region, document: "orders/{orderId}", secrets: [stripeKey], retry: true,
}, async (event) => {
  if (event.data?.after.data()?.status !== "DELIVERED" || event.data?.before.data()?.status === "DELIVERED") return;
  await resolveOrderProblem(getFirestore(), event.params.orderId);
  await payout(event.params.orderId);
});

exports.resumePayoutOnProblemResolution = onDocumentWritten({
  region, document: "orderProblems/{orderId}", secrets: [stripeKey], retry: true,
}, async (event) => {
  if (event.data?.before.data()?.status !== "OPEN" || event.data?.after.data()?.status !== "RESOLVED") return;
  await payout(event.params.orderId);
});

function endpoint(handler, dependsOnStripe = true) {
  return onCall({ region, secrets: dependsOnStripe ? [stripeKey] : [] }, async (request) => {
    if (!request.auth?.uid) throw new HttpsError("unauthenticated", "Sign in to continue.");
    const { email, email_verified: emailVerified } = request.auth.token;
    // Match the campus eligibility rule used by the app and Firestore (#529).
    if (emailVerified !== true || typeof email !== "string" || !/^[^@\s]+@epfl\.ch$/i.test(email)) {
      throw new HttpsError("permission-denied", "Verify your EPFL email to continue.");
    }
    try {
      return await handler(dependsOnStripe ? service() : null, request.auth.uid, request.data, email);
    } catch (error) {
      if (error instanceof HttpsError) throw error;
      logger.warn("Stripe payment operation failed", { type: error.type, code: error.code });
      throw new HttpsError("unavailable", "Payment provider unavailable. Retry the same operation.");
    }
  });
}

exports.reportOrderProblem = endpoint((_payments, uid, data) => reportOrderProblem(getFirestore(), uid, data), false);
for (const [name, collection] of [["resolveProblemOnReceipt", "orders"], ["resolveProblemOnRefund", "refunds"], ["resolveProblemOnSettlement", "orderSettlements"]]) {
  exports[name] = onDocumentWritten({ region, document: collection + "/{orderId}" },
    (event) => resolveOrderProblem(getFirestore(), event.params.orderId));
}
exports.updateDeliveryProgress = endpoint((_payments, uid, data) => updateDeliveryProgress(getFirestore(), uid, data), false);
exports.setShoppingChecklistPurchased = endpoint(
  (_payments, uid, data) => setShoppingChecklistPurchased(getFirestore(), uid, data), false);
exports.proposeOrderTerms = endpoint((_payments, uid, data) => negotiateOrder(getFirestore(), uid, data, "propose"), false);
exports.respondToOrderTerms = endpoint((_payments, uid, data) => negotiateOrder(getFirestore(), uid, data, "respond"), false);
exports.expireUnpaidOrder = endpoint((_payments, uid, data) => expireUnpaidOrder(getFirestore(), uid, onlyOrderId(data)), false);
exports.startStripeOnboarding = endpoint((payments, uid, _data, email) => payments.startOnboarding(uid, email));
exports.getStripeOnboardingStatus = endpoint((payments, uid) => payments.getOnboardingStatus(uid));
exports.getStripeCheckoutOptions = endpoint(async (payments) => {
  const key = publishableKey.value();
  if (!/^pk_test_[A-Za-z0-9]+$/.test(key)) {
    throw new HttpsError("failed-precondition", "Stripe sandbox checkout is not configured.", { reason: "CHECKOUT_UNAVAILABLE" });
  }
  return { publishableKey: key, methods: await payments.getCheckoutMethods() };
});
exports.startStripePayment = endpoint((payments, uid, data) => payments.startPayment(uid, data?.orderId, data?.method));
exports.cancelStripePayment = endpoint((payments, uid, data) => payments.cancelPayment(uid, onlyOrderId(data)));
exports.getStripePaymentStatus = endpoint((payments, uid, data) => payments.getPaymentStatus(uid, data?.orderId));

function onlyOrderId(data) {
  if (!data || Object.keys(data).length !== 1 || !Object.hasOwn(data, "orderId")) {
    throw new HttpsError("invalid-argument", "Only orderId is accepted for this operation.");
  }
  return data.orderId;
}
exports.prepareStripeHandoff = endpoint((payments, uid, data) => payments.prepareHandoff(uid, onlyOrderId(data)));
exports.startStripeRefund = endpoint((payments, uid, data) => payments.startRefund(uid, onlyOrderId(data)));
exports.getStripeRefundStatus = endpoint((payments, uid, data) => payments.getRefundStatus(uid, onlyOrderId(data)));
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
    if (refundEvents.has(event.type)) {
      await payments.reconcileRefund(event.data.object);
      await payments.reconcileHandoffRefund(event.data.object);
      await payments.reconcileLateRefund(event.data.object);
    } else await payments.reconcilePayment(event.data.object, true);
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
