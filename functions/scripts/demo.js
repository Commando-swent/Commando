// AI assistance: OpenAI Codex. Run a two-account sandbox checkout against local Firebase.
const assert = require("node:assert/strict");
const { createHash, randomUUID } = require("node:crypto");
const { initializeApp, deleteApp } = require("firebase-admin/app");
const { getAuth } = require("firebase-admin/auth");
const { getFirestore } = require("firebase-admin/firestore");
const Stripe = require("stripe");

const project = "demo-commando";
const region = "europe-west6";

function localHost(variable) {
  const host = process.env[variable];
  assert.match(host ?? "", /^(127\.0\.0\.1|localhost):\d+$/, variable + " must point to a local emulator");
  return host;
}

async function signIn(authHost, auth, email, password) {
  const call = (method) => fetch(`http://${authHost}/identitytoolkit.googleapis.com/v1/accounts:${method}?key=local`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ email, password, returnSecureToken: true }),
  });
  let response = await call("signInWithPassword");
  if (!response.ok) response = await call("signUp");
  assert.ok(response.ok, "Could not sign in to the Firebase Auth emulator");
  const user = await response.json();
  const { emailVerified } = await auth.getUser(user.localId);
  if (emailVerified) return user;

  await auth.updateUser(user.localId, { emailVerified: true });
  response = await call("signInWithPassword");
  assert.ok(response.ok, "Could not refresh the verified emulator account");
  return response.json();
}

async function invoke(host, name, user, data = {}) {
  const response = await fetch(`http://${host}/${project}/${region}/${name}`, {
    method: "POST",
    headers: { Authorization: "Bearer " + user.idToken, "Content-Type": "application/json" },
    body: JSON.stringify({ data }),
  });
  const result = await response.json();
  assert.ok(response.ok, result.error?.message || name + " failed");
  return result.result;
}

async function main() {
  const authHost = localHost("FIREBASE_AUTH_EMULATOR_HOST");
  const functionHost = localHost("FUNCTIONS_EMULATOR_HOST");
  localHost("FIRESTORE_EMULATOR_HOST");
  const key = process.env.STRIPE_TEST_SECRET_KEY;
  assert.match(key ?? "", /^(sk|rk)_test_/,
    "A Stripe sandbox key is required");
  const password = process.env.COMMANDO_DEMO_PASSWORD;
  assert.ok(password?.length >= 6, "Set a local-only demo password");
  const stripe = new Stripe(key);
  const app = initializeApp({ projectId: project });
  try {
    const db = getFirestore(app);
    const auth = getAuth(app);
    const [requester, commando] = await Promise.all([
      signIn(authHost, auth, "commando-demo-requester@epfl.ch", password),
      signIn(authHost, auth, "commando-demo-beneficiary@epfl.ch", password),
    ]);
    const fixtureAccount = process.env.COMMANDO_DEMO_BENEFICIARY;
    if (fixtureAccount) {
      assert.match(fixtureAccount, /^acct_[A-Za-z0-9]+$/);
      const account = await stripe.accounts.retrieve(fixtureAccount);
      assert.ok(account.capabilities?.transfers === "active" && account.payouts_enabled,
        "The sandbox beneficiary must already have payouts and transfers enabled");
      const beneficiary = db.collection("stripeBeneficiaries").doc(commando.localId);
      await db.runTransaction(async (tx) => {
        const existing = (await tx.get(beneficiary)).data();
        if (existing) assert.ok(existing.accountId === fixtureAccount, "The demo account already has a beneficiary");
        else tx.create(beneficiary, { accountId: fixtureAccount });
      });
    }
    const status = await invoke(functionHost, "getStripeOnboardingStatus", commando);
    if (!status.transfersEnabled || !status.payoutsEnabled) {
      const onboarding = await invoke(functionHost, "startStripeOnboarding", commando);
      if (onboarding.onboardingUrl) {
        console.log("Open this single-use test link in your browser and complete Stripe onboarding:");
        console.log(onboarding.onboardingUrl);
      } else {
        console.log("Stripe is verifying the test beneficiary. Run the demo again when it is ready.");
      }
      return;
    }

    const tripId = randomUUID();
    const orderId = randomUUID();
    const amount = 1250;
    const partialHandoff = process.argv.includes("--partial-handoff");
    const now = new Date();
    const scheduledAt = new Date(now.getTime() + 24 * 60 * 60 * 1000);
    const prepareAndroid = process.argv.includes("--prepare-android");
    await Promise.all([
      db.collection("trips").doc(tripId).set({
        ownerId: commando.localId, status: "PUBLISHED", createdAt: now, updatedAt: now,
        scheduledAt, openOrderCount: 1,
        store: { name: prepareAndroid ? "Stripe Sandbox · Campus shop" : "Stripe CLI · Campus shop",
          latitude: 46.5191, longitude: 6.5668 },
        handoffLocation: { name: "Rolex Learning Center", latitude: 46.5184, longitude: 6.5681 },
      }),
      db.collection("orders").doc(orderId).set({
        tripId, requesterId: requester.localId, status: "PENDING", commissionCents: 200,
        createdAt: now, paymentProvider: "stripe", revision: 0,
        items: [{ productId: "demo-item", name: "Demo item", unitPriceCents: 1000, quantity: 1 }],
      }),
    ]);

    await invoke(functionHost, "proposeOrderTerms", commando, {
      orderId, operationId: randomUUID(), expectedRevision: 0,
      terms: { feeCents: 250, location: "Rolex Learning Center", atMillis: scheduledAt.getTime() },
    });
    await invoke(functionHost, "respondToOrderTerms", requester, {
      orderId, decision: "ACCEPT", operationId: randomUUID(), expectedRevision: 1,
    });
    if (prepareAndroid) {
      const options = await invoke(functionHost, "getStripeCheckoutOptions", requester);
      assert.ok(options.methods.includes("CARD"), "The demo needs a configured sandbox card method.");
      console.log("Created Stripe-only CHF 12.50 order " + orderId + " for the two demo identities.");
      return;
    }
    const payload = { orderId, method: "CARD" };
    const payment = await invoke(functionHost, "startStripePayment", requester, payload);
    const duplicate = await invoke(functionHost, "startStripePayment", requester, payload);
    assert.equal(payment.status, "PENDING");
    assert.ok(payment.clientSecret?.startsWith("pi_"));
    assert.ok(payment.clientSecret === duplicate.clientSecret, "Retry used a different PaymentIntent");
    const intentId = payment.clientSecret.split("_secret_")[0];
    const intent = await stripe.paymentIntents.confirm(intentId, {
      payment_method: "pm_card_visa",
      return_url: process.env.STRIPE_PAYMENT_RETURN_URL ||
        `http://${functionHost}/${project}/${region}/stripeOnboardingReturn`,
    });
    assert.equal(intent.status, "succeeded");
    assert.equal(intent.amount_received, amount);
    assert.equal(intent.currency, "chf");

    const operation = (await db.collection("stripePayments").doc(orderId).get()).data();
    const beneficiary = (await db.collection("stripeBeneficiaries").doc(commando.localId).get()).data();
    assert.equal(intent.metadata.commandoAccountId, beneficiary.accountId);
    assert.equal(operation.accountId, beneficiary.accountId);

    const ref = db.collection("payments").doc(orderId);
    for (let attempt = 0; attempt < 30; attempt++) {
      if ((await ref.get()).data().status === "CONFIRMED") {
        console.log("Sandbox passed: CHF 12.50 from negotiated revision 1, same intent on retry, signed webhook confirmed.");
        if (partialHandoff) {
          // This emulator-only fixture represents a cheaper replacement accepted by the requester.
          const key = createHash("sha256").update("demo-item").digest("hex");
          await db.collection("orders").doc(orderId).collection("replacementProposals").doc(key).set({
            productId: "demo-item", name: "Replacement item", unitPriceCents: 750,
            response: "ACCEPTED", proposedAt: now, respondedAt: now,
          });
          const prepare = () => invoke(functionHost, "prepareStripeHandoff", commando, { orderId });
          assert.equal((await prepare()).status, "CONFIRMED");
          assert.equal((await prepare()).status, "CONFIRMED");
          const settlement = (await db.collection("orderSettlements").doc(orderId).get()).data();
          assert.equal(settlement.finalAmountCents, 1000);
          assert.equal(settlement.refundedCents, 250);
          const refunds = await stripe.refunds.list({ payment_intent: intentId });
          assert.equal(refunds.data.length, 1);
          assert.equal(refunds.data[0].amount, 250);
          console.log("Partial handoff passed: one CHF 2.50 Stripe refund, final total CHF 10.00.");
        }
        return;
      }
      await new Promise((resolve) => setTimeout(resolve, 1000));
    }
    throw new Error("The payment succeeded in Stripe but no signed webhook arrived. Check Stripe CLI forwarding.");
  } finally {
    await deleteApp(app);
  }
}

main().catch((error) => {
  // Do not dump full Stripe errors, request headers or assertions containing secrets.
  console.error(error.type ? "Stripe request failed: " + (error.code || error.type) : error.message);
  process.exitCode = 1;
});
