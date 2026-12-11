// AI assistance: Claude Code. The emulator Stripe stand-in must stay unreachable outside the emulator.
const assert = require("node:assert/strict");
const { randomUUID } = require("node:crypto");
const { after, before, test } = require("node:test");
const { initializeApp, deleteApp } = require("firebase-admin/app");
const { getFirestore, Timestamp } = require("firebase-admin/firestore");
const {
  createEmulatorStripeProvider, usesEmulatorStripe, intentCollection,
} = require("../src/emulator-stripe-provider");
const { createPaymentService } = require("../src/payment-service");

const emulator = { FUNCTIONS_EMULATOR: "true", GCLOUD_PROJECT: "demo-commando", COMMANDO_EMULATOR_STRIPE: "true" };
let app;
let db;

before(() => {
  assert.match(process.env.FIRESTORE_EMULATOR_HOST ?? "", /^(127\.0\.0\.1|localhost):\d+$/);
  app = initializeApp({ projectId: emulator.GCLOUD_PROJECT }, "emulator-stripe-tests");
  db = getFirestore(app);
});

after(async () => { if (app) await deleteApp(app); });

test("the stand-in needs the emulator, a demo project and an explicit opt-in", () => {
  assert.equal(usesEmulatorStripe(emulator), true);
  for (const env of [
    { ...emulator, FUNCTIONS_EMULATOR: undefined },
    { ...emulator, GCLOUD_PROJECT: "command-o" },
    { ...emulator, GCLOUD_PROJECT: undefined },
    { ...emulator, COMMANDO_EMULATOR_STRIPE: undefined },
    {},
  ]) {
    assert.equal(usesEmulatorStripe(env), false);
    assert.throws(() => createEmulatorStripeProvider(db, env), { code: "failed-precondition" });
  }
});

test("a replayed creation returns the same intent, as a Stripe idempotency key does", async () => {
  const provider = createEmulatorStripeProvider(db, emulator);
  const reservation = { operationId: randomUUID(), amountCents: 1275, accountId: "acct_owner" };
  const orderId = randomUUID();
  const created = await provider.createPayment(orderId, reservation, "card");
  assert.deepEqual(await provider.createPayment(orderId, { ...reservation, amountCents: 1 }, "card"), created);
  assert.deepEqual(await provider.getPayment(created.id), created);
  assert.match(created.client_secret, /^pi_\w+_secret_\w+$/);
  assert.equal((await db.collection(intentCollection).doc(created.id).get()).exists, true);
  await assert.rejects(provider.getPayment("pi_missing"), /No such payment_intent/);
});

test("the payment service pays an onboarded Commando and confirms only a signed success", async () => {
  const provider = createEmulatorStripeProvider(db, emulator);
  const service = createPaymentService({ db, provider });
  const [orderId, tripId, requester, owner] = [randomUUID(), randomUUID(), randomUUID(), randomUUID()];
  await db.collection("trips").doc(tripId).set({ ownerId: owner, status: "PUBLISHED" });
  await db.collection("orders").doc(orderId).set({
    requesterId: requester, tripId, status: "ACCEPTED", commissionCents: 275,
    agreedTerms: { revision: 0, proposerId: requester, acceptedBy: owner, feeCents: 275,
      location: "EPFL", at: Timestamp.now(), totalCents: 1275 },
    items: [{ productId: "apple", name: "Apple", unitPriceCents: 500, quantity: 2 }],
  });

  assert.equal((await service.startOnboarding(owner, "commando@epfl.ch")).onboardingUrl, null);
  assert.deepEqual(await service.getCheckoutMethods(), ["CARD"]);
  const { status, clientSecret } = await service.startPayment(requester, orderId, "CARD");
  assert.equal(status, "PENDING");
  const intent = await provider.getPayment(clientSecret.split("_secret_")[0]);
  assert.equal(intent.amount, 1275);

  const succeeded = { ...intent, status: "succeeded", amount_received: intent.amount };
  assert.equal(await service.reconcilePayment(succeeded), "PENDING");
  assert.equal(await service.reconcilePayment(succeeded, true), "CONFIRMED");
  assert.equal((await db.collection("payments").doc(orderId).get()).data().status, "CONFIRMED");
});
