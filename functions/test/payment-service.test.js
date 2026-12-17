// AI assistance: OpenAI Codex. Exercise the real Firestore transaction boundary with a fake Stripe.
// AI assistance: Claude Code; skipped items (#655); answer window (#675); default Stripe checkout (#765).
const assert = require("node:assert/strict");
const { randomUUID, createHash } = require("node:crypto");
const { after, before, test } = require("node:test");
const { initializeApp, deleteApp } = require("firebase-admin/app");
const { getAuth } = require("firebase-admin/auth");
const { getFirestore, FieldValue, Timestamp } = require("firebase-admin/firestore");
const { negotiateOrder } = require("../src/order-negotiation");
const { expireUnpaidOrder } = require("../src/order-expiry");
const { createPaymentService } = require("../src/payment-service");
const { createOrderPayout } = require("../src/order-payout");

const project = "demo-commando";
let app;
let db;

before(() => {
  assert.match(process.env.FIRESTORE_EMULATOR_HOST ?? "", /^(127\.0\.0\.1|localhost):\d+$/);
  assert.match(process.env.FIREBASE_AUTH_EMULATOR_HOST ?? "", /^(127\.0\.0\.1|localhost):\d+$/);
  app = initializeApp({ projectId: project }, "payment-tests");
  db = getFirestore(app);
});

after(async () => { if (app) await deleteApp(app); });

async function fixture(firestore = db) {
  const db = firestore;
  const orderId = randomUUID();
  const requester = await signIn();
  const owner = randomUUID();
  const outsider = randomUUID();
  const tripId = randomUUID();
  const trip = db.collection("trips").doc(tripId);
  const amount = 1275;
  const order = db.collection("orders").doc(orderId);
  const payment = db.collection("payments").doc(orderId);
  const operation = db.collection("stripePayments").doc(orderId);
  await Promise.all([
    order.set({
      requesterId: requester.localId, tripId, status: "ACCEPTED", commissionCents: 275,
      agreedTerms: { revision: 0, proposerId: requester.localId, acceptedBy: owner,
        feeCents: 275, location: "EPFL", at: Timestamp.now(), totalCents: 1275 },
      items: [{ productId: "apple", name: "Apple", unitPriceCents: 500, quantity: 2 }],
    }),
    trip.set({ ownerId: owner, status: "PUBLISHED", openOrderCount: 1,
      scheduledAt: Timestamp.fromMillis(Date.now() + 3600_000), handoffLocation: { name: "EPFL" } }),
  ]);
  const intents = new Map();
  const accounts = new Map();
  const attempts = [];
  const refunds = new Map();
  const refundAttempts = [];
  let loseRefundReply = false;
  let loseCreateResponse = false;
  let time = Date.now();
  const provider = {
    async createBeneficiary(key) {
      if (!accounts.has(key)) accounts.set(key, "acct_" + key);
      return accounts.get(key);
    },
    async getBeneficiary(accountId) {
      assert.ok([...accounts.values()].includes(accountId));
      return {
        detailsSubmitted: this.ready,
        transfersEnabled: this.ready,
        payoutsEnabled: this.ready,
      };
    },
    ready: true,
    async isPaymentMethodEnabled(type) { return type === "card"; },
    refundStatus: "succeeded",
    failBeforeRefund: false,
    cacheRefundError: false,
    hideRefunds: false,
    async createRefund(id, operation) {
      refundAttempts.push(operation.operationId);
      if (this.failBeforeRefund) throw new Error("Refund transport unavailable");
      if (!refunds.has(operation.operationId)) refunds.set(operation.operationId, {
        id: "re_" + operation.operationId, payment_intent: operation.intentId,
        amount: operation.amountCents, currency: "chf", livemode: false, status: this.refundStatus,
        metadata: { commandoOrderId: id, commandoOperationId: operation.operationId,
          commandoPaymentOperationId: operation.paymentOperationId },
      });
      if (this.cacheRefundError) throw new Error("Cached refund 500");
      if (loseRefundReply) { loseRefundReply = false; throw new Error("Lost refund reply"); }
      return structuredClone(refunds.get(operation.operationId));
    },
    async getRefund(id) { return structuredClone([...refunds.values()].find((r) => r.id === id)); },
    async findRefund(intentId, operationId) {
      if (this.hideRefunds) return null;
      return structuredClone([...refunds.values()].find((r) => r.payment_intent === intentId && r.metadata.commandoOperationId === operationId) ?? null);
    },
    async createOnboardingLink(accountId) { return "https://connect.stripe.com/" + accountId; },
    async createPayment(id, reservation, type) {
      attempts.push(reservation.operationId);
      if (!intents.has(reservation.operationId)) {
        intents.set(reservation.operationId, {
          id: "pi_" + reservation.operationId, livemode: false, currency: "chf",
          amount: reservation.amountCents, amount_received: 0, payment_method_types: [type],
          client_secret: "fixture", status: "requires_payment_method",
          metadata: { commandoOrderId: id, commandoOperationId: reservation.operationId, commandoAccountId: reservation.accountId },
        });
      }
      if (loseCreateResponse) {
        loseCreateResponse = false;
        throw new Error("Connection closed after provider creation");
      }
      return structuredClone(intents.get(reservation.operationId));
    },
    async cancelPayment(id) {
      const intent = [...intents.values()].find((value) => value.id === id);
      intent.status = "canceled";
      return structuredClone(intent);
    },
    async getPayment(id) {
      return structuredClone([...intents.values()].find((intent) => intent.id === id));
    },
  };
  const service = createPaymentService({ db, provider, now: () => time });
  return {
    orderId, owner, requester, outsider, tripId, trip, payment, operation, order, provider, service, amount, intents, accounts, attempts, refunds, refundAttempts,
    dropRefundReply() { loseRefundReply = true; },
    async start(method = "CARD") { return service.startPayment(requester.localId, orderId, method); },
    getIntent() { return [...intents.values()][0]; },
    dropNextResponse() { loseCreateResponse = true; },
    now: () => time,
    advance(hours) { time += hours * 3_600_000; },
  };
}

async function signIn() {
  const response = await fetch(`http://${process.env.FIREBASE_AUTH_EMULATOR_HOST}/identitytoolkit.googleapis.com/v1/accounts:signUp?key=local`, {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ returnSecureToken: true }),
  });
  assert.equal(response.status, 200);
  return response.json();
}

async function verifiedSignIn(user) {
  const email = randomUUID() + "@epfl.ch";
  const password = randomUUID();
  await getAuth(app).updateUser(user.localId, { email, password, emailVerified: true });
  const response = await fetch(`http://${process.env.FIREBASE_AUTH_EMULATOR_HOST}/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=local`, {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ email, password, returnSecureToken: true }),
  });
  assert.equal(response.status, 200);
  return response.json();
}

function clientRead(path, token) {
  return fetch(`http://${process.env.FIRESTORE_EMULATOR_HOST}/v1/projects/${project}/databases/(default)/documents/${path}`, {
    headers: { Authorization: "Bearer " + token },
  });
}

test("repeated onboarding calls reuse the beneficiary and expose resumable status", async () => {
  const f = await fixture();
  assert.equal((await f.service.getOnboardingStatus(f.owner)).started, false);
  f.provider.ready = false;
  const [first, retry] = await Promise.all([f.service.startOnboarding(f.owner, "commando@example.test"), f.service.startOnboarding(f.owner, "commando@example.test")]);
  assert.equal(first.onboardingUrl, retry.onboardingUrl);
  assert.equal((await f.service.getOnboardingStatus(f.owner)).started, true);
  assert.equal(f.accounts.size, 1);
  f.provider.ready = true;
  assert.equal((await f.service.startOnboarding(f.owner, "commando@example.test")).onboardingUrl, null);
});

test("checkout options hide payment methods disabled by Stripe", async () => {
  const f = await fixture();
  assert.deepEqual(await f.service.getCheckoutMethods(), ["CARD"]);
});

test("a Stripe-only order refuses a simulated payment written by its verified requester", async () => {
  const f = await fixture();
  await f.order.update({ paymentProvider: "stripe" });
  const user = await verifiedSignIn(f.requester);
  assert.ok(user.idToken);
  const write = () => fetch(`http://${process.env.FIRESTORE_EMULATOR_HOST}/v1/projects/${project}/databases/(default)/documents/payments?documentId=${f.orderId}`, {
    method: "POST", headers: { Authorization: "Bearer " + user.idToken, "Content-Type": "application/json" },
    body: JSON.stringify({ fields: { orderId: { stringValue: f.orderId }, requesterId: { stringValue: f.requester.localId },
      amountCents: { integerValue: f.amount }, method: { stringValue: "CARD" }, status: { stringValue: "CONFIRMED" } } }),
  });
  assert.equal((await write()).status, 403);
  await f.order.update({ paymentProvider: FieldValue.delete() });
  const config = db.doc("paymentConfig/checkout");
  await config.set({ stripeRequired: true });
  try {
    assert.equal((await write()).status, 403);
    // Without an administrator's config, the rules require Stripe as well.
    await config.delete();
    assert.equal((await write()).status, 403);
  } finally {
    await config.set({ stripeRequired: false });
  }
  // Only an explicit legacy window admits the simulated write.
  assert.equal((await write()).status, 200);
});

test("a requester cannot be charged until the trip owner is ready for payouts", async () => {
  const f = await fixture();
  await assert.rejects(f.start(), { code: "failed-precondition" });
  await f.service.startOnboarding(f.owner, "commando@example.test");
  f.provider.ready = false;
  await assert.rejects(f.start(), { code: "failed-precondition" });
  assert.equal((await f.payment.get()).exists, false);
  assert.equal(f.intents.size, 0);
});

test("outsiders and the trip owner cannot create the requester charge", async () => {
  const f = await fixture();
  for (const uid of [f.owner, f.outsider]) {
    await assert.rejects(f.service.startPayment(uid, f.orderId, "CARD"), { code: "permission-denied" });
  }
  assert.equal(f.intents.size, 0);
});

test("a concurrent retry uses the accepted total and the trip owner's connected account", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  const [first, second] = await Promise.all([f.start("TWINT"), f.start("TWINT")]);
  assert.deepEqual(first, second);
  assert.equal(f.intents.size, 1);
  const intent = f.getIntent();
  assert.equal(intent.amount, f.amount);
  assert.equal(intent.metadata.commandoAccountId, [...f.accounts.values()][0]);
  assert.deepEqual(intent.payment_method_types, ["twint"]);
  await assert.rejects(f.start("CARD"), { code: "failed-precondition" });
});

test("a lost provider response for a historical agreement reuses the original idempotency key", async () => {
  const f = await fixture();
  await f.order.update({ "agreedTerms.at": Timestamp.fromMillis(1000) });
  await f.service.startOnboarding(f.owner, "commando@example.test");
  f.dropNextResponse();
  await assert.rejects(f.start(), /Connection closed/);
  assert.equal((await f.payment.get()).data().status, "PENDING");
  await f.start();
  assert.equal(f.intents.size, 1);
  assert.equal(f.attempts.length, 2);
  assert.equal(f.attempts[0], f.attempts[1]);
  assert.equal((await f.operation.get()).data().intentId, f.getIntent().id);
});

test("an unresolved creation stops retrying before Stripe can evict its idempotency key", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  f.dropNextResponse();
  await assert.rejects(f.start());
  f.advance(24);
  await assert.rejects(f.start(), { code: "failed-precondition" });
  assert.equal(f.attempts.length, 1);
});

test("signed-event payloads with a different amount or beneficiary cannot confirm an order", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  await f.start();
  const intent = { ...f.getIntent(), status: "succeeded", amount_received: f.amount };
  for (const unrelated of [
    { ...intent, amount: f.amount + 1 },
    { ...intent, currency: "usd" },
    { ...intent, livemode: true },
    { ...intent, metadata: { ...intent.metadata, commandoAccountId: "acct_wrong" } },
    { ...intent, id: "pi_wrong" },
  ]) {
    assert.equal(await f.service.reconcilePayment(unrelated), null);
  }
  assert.equal((await f.payment.get()).data().status, "PENDING");
});

test("duplicates and delayed failure events cannot regress a confirmed payment", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  await f.start();
  const stale = structuredClone(f.getIntent());
  const success = { ...stale, status: "succeeded", amount_received: f.amount };
  for (const event of [success, success, stale]) {
    assert.equal(await f.service.reconcilePayment(event, true), "CONFIRMED");
  }
  assert.deepEqual(await f.start(), { status: "CONFIRMED", clientSecret: null });
});

test("participants can recover provider status while provider-only documents stay private", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  await f.start();
  Object.assign(f.getIntent(), { status: "succeeded", amount_received: f.amount });
  assert.deepEqual(await f.service.getPaymentStatus(f.owner, f.orderId), { status: "PENDING" });
  assert.equal(await f.service.reconcilePayment(f.getIntent()), "PENDING");
  await f.service.reconcilePayment(f.getIntent(), true);
  assert.deepEqual(await f.service.getPaymentStatus(f.owner, f.orderId), { status: "CONFIRMED" });
  assert.deepEqual(await f.service.getPaymentStatus(f.requester.localId, f.orderId), { status: "CONFIRMED" });
  await assert.rejects(f.service.getPaymentStatus(f.outsider, f.orderId), { code: "permission-denied" });
  const token = f.requester.idToken;
  assert.equal((await clientRead("payments/" + f.orderId, token)).status, 200);
  assert.equal((await clientRead("stripePayments/" + f.orderId, token)).status, 403);
  assert.equal((await clientRead("stripeBeneficiaries/" + f.owner, token)).status, 403);
});

test("a canceled Stripe attempt permits one new intent and still blocks simulated rewrites", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  await f.start();
  assert.equal(await f.service.reconcilePayment({ ...f.getIntent(), status: "canceled" }), "FAILED");
  const canceled = { ...f.getIntent(), status: "canceled" };
  const response = await fetch(`http://${process.env.FIRESTORE_EMULATOR_HOST}/v1/projects/${project}/databases/(default)/documents/payments/${f.orderId}`, {
    method: "PATCH",
    headers: { Authorization: "Bearer " + f.requester.idToken, "Content-Type": "application/json" },
    body: JSON.stringify({ fields: {
      orderId: { stringValue: f.orderId }, requesterId: { stringValue: f.requester.localId },
      status: { stringValue: "CONFIRMED" }, method: { stringValue: "CARD" },
      amountCents: { integerValue: String(f.amount) },
    } }),
  });
  assert.equal(response.status, 403);
  const [first, duplicate] = await Promise.all([f.start(), f.start()]);
  assert.equal(first.status, "PENDING");
  assert.ok(first.clientSecret);
  assert.deepEqual(first, duplicate);
  assert.equal(f.intents.size, 2);
  const replacement = (await f.operation.get()).data();
  assert.notEqual(replacement.intentId, canceled.id);
  assert.equal(await f.service.reconcilePayment(canceled), null);
  const paid = { ...f.intents.get(replacement.operationId), status: "succeeded", amount_received: f.amount };
  assert.equal(await f.service.reconcilePayment(paid, true), "CONFIRMED");
});

const functionsHost = process.env.FUNCTIONS_EMULATOR_HOST;
test("the HTTP webhook rejects unsigned requests and reconciles a signed unversioned payment",
  async () => {
    assert.match(functionsHost, /^(127\.0\.0\.1|localhost):\d+$/);
    const signingSecret = process.env.STRIPE_WEBHOOK_SECRET;
    assert.ok(signingSecret, "Export the signing fixture used by the Functions emulator");
    const f = await fixture();
    await f.service.startOnboarding(f.owner, "commando@example.test");
    await f.start();
    const { operationId, intentId } = (await f.operation.get()).data();
    await f.operation.update({ termsRevision: FieldValue.delete(), intentId: FieldValue.delete() });
    await f.order.update({ agreedTerms: FieldValue.delete() });
    const payload = JSON.stringify({
      id: "evt_fixture", livemode: false, type: "payment_intent.succeeded",
      data: { object: { ...f.getIntent(), status: "succeeded", amount_received: f.amount } },
    });
    const url = `http://${functionsHost}/${project}/europe-west6/stripePaymentWebhook`;
    const post = (signature) => fetch(url, {
      method: "POST", headers: { "Content-Type": "application/json", "Stripe-Signature": signature },
      body: payload,
    });
    assert.equal((await post("invalid-fixture")).status, 400);
    assert.equal((await f.payment.get()).data().status, "PENDING");
    const Stripe = require("stripe");
    const signature = Stripe.webhooks.generateTestHeaderString({ payload, secret: signingSecret });
    assert.equal((await post(signature)).status, 204);
    assert.equal((await post(signature)).status, 204);
    assert.equal((await f.payment.get()).data().status, "CONFIRMED");
    const recovered = (await f.operation.get()).data();
    assert.equal(recovered.operationId, operationId);
    assert.equal(recovered.intentId, intentId);
    assert.deepEqual(await f.service.getPaymentStatus(f.owner, f.orderId), { status: "CONFIRMED" });
    assert.deepEqual(await f.start(), { status: "CONFIRMED", clientSecret: null });
    assert.deepEqual(f.attempts, [operationId]);
  });


test("payment and refund callables require a verified email of any domain", async () => {
  const functionsHost = process.env.FUNCTIONS_EMULATOR_HOST;
  assert.match(functionsHost ?? "", /^(127\.0\.0\.1|localhost):\d+$/);
  const authHost = process.env.FIREBASE_AUTH_EMULATOR_HOST;
  const invoke = (name, token, data = {}) => fetch(`http://${functionsHost}/${project}/europe-west6/${name}`, {
    method: "POST",
    headers: { ...(token && { Authorization: "Bearer " + token }), "Content-Type": "application/json" },
    body: JSON.stringify({ data }),
  });

  for (const name of ["getStripeOnboardingStatus", "startStripeRefund", "getStripeRefundStatus"]) {
    assert.equal((await invoke(name)).status, 401);
  }
  for (const [domain, emailVerified, expectedStatus] of [
    ["epfl.ch", false, 403],
    ["example.test", false, 403],
    ["example.test", true, 200],
    ["epfl.ch", true, 200],
  ]) {
    const email = randomUUID() + "@" + domain;
    const password = randomUUID();
    await getAuth(app).createUser({ email, password, emailVerified });
    const signIn = await fetch(`http://${authHost}/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=local`, {
      method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email, password, returnSecureToken: true }),
    });
    assert.equal(signIn.status, 200);
    const { idToken } = await signIn.json();
    const response = await invoke("getStripeOnboardingStatus", idToken);
    assert.equal(response.status, expectedStatus);
    if (response.ok) assert.equal((await response.json()).result.started, false);
    for (const name of ["startStripeRefund", "getStripeRefundStatus"]) {
      assert.equal((await invoke(name, idToken, { orderId: "missing-order" })).status,
        expectedStatus === 200 ? 404 : expectedStatus);
      if (expectedStatus === 200) {
        for (const extra of [{ amountCents: 1 }, { status: "CONFIRMED" }]) {
          assert.equal((await invoke(name, idToken, { orderId: "missing-order", ...extra })).status, 400);
        }
      }
    }
  }
});


async function capturedRefundFixture(firestore = db) {
  const f = await fixture(firestore);
  await f.service.startOnboarding(f.owner, "commando@example.test");
  await f.start();
  Object.assign(f.getIntent(), { status: "succeeded", amount_received: f.amount });
  await f.service.reconcilePayment(f.getIntent(), true);
  f.refund = db.collection("refunds").doc(f.orderId);
  f.refundOperation = db.collection("stripeRefunds").doc(f.orderId);
  return f;
}

test("refund status leaves legacy simulated records to the existing repository", async () => {
  const f = await capturedRefundFixture();
  await f.payment.update({ provider: require("firebase-admin/firestore").FieldValue.delete() });
  await f.refund.set({ status: "CONFIRMED" });
  assert.deepEqual(await f.service.getRefundStatus(f.requester.localId, f.orderId), { status: null });
  assert.equal(f.refundAttempts.length, 0);
  await assert.rejects(f.service.startRefund(f.owner, f.orderId),
    (e) => e.details.reason === "NOT_CAPTURED");
});

test("pending requester orders cannot start a Stripe refund", async () => {
  const f = await capturedRefundFixture();
  await f.order.update({ status: "PENDING" });
  await assert.rejects(f.service.startRefund(f.requester.localId, f.orderId),
    (e) => e.details.reason === "INELIGIBLE");
  assert.equal(f.refundAttempts.length, 0);
  assert.equal((await f.refund.get()).exists, false);
});

for (const status of ["READY_FOR_HANDOFF", "DELIVERED", "CANCELLED", "REJECTED"]) {
  test(`an order already ${status} cannot reserve a refund`, async () => {
    const f = await capturedRefundFixture();
    await f.order.update({ status });
    await assert.rejects(f.service.startRefund(f.owner, f.orderId),
      (e) => e.details.reason === "INELIGIBLE");
    assert.equal(f.refundAttempts.length, 0);
    assert.equal((await f.refund.get()).exists, false);
  });
}

test("only the eligible participant can reserve a captured-payment refund", async () => {
  const f = await capturedRefundFixture();
  await assert.rejects(f.service.startRefund(f.outsider, f.orderId), { code: "permission-denied" });
  await assert.rejects(f.service.getRefundStatus(f.outsider, f.orderId), { code: "permission-denied" });
  await assert.rejects(f.service.startRefund(f.requester.localId, f.orderId),
    (e) => e.code === "failed-precondition" && e.details.reason === "INELIGIBLE");
  await f.payment.update({ status: "PENDING" });
  await assert.rejects(f.service.startRefund(f.owner, f.orderId),
    (e) => e.code === "failed-precondition" && e.details.reason === "NOT_CAPTURED");
  assert.equal(f.refunds.size, 0);
  assert.equal((await f.refund.get()).exists, false);
});

test("concurrent refunds reuse one captured total and leave cancellation to its existing operation", async () => {
  const f = await capturedRefundFixture();
  const results = await Promise.all([f.service.startRefund(f.owner, f.orderId), f.service.startRefund(f.owner, f.orderId)]);
  assert.deepEqual(results, [{ status: "CONFIRMED" }, { status: "CONFIRMED" }]);
  assert.equal(f.refunds.size, 1);
  const refund = (await f.refund.get()).data();
  assert.equal(refund.operationId, "refund-" + f.orderId);
  assert.equal(refund.amountCents, f.amount);
  assert.equal(refund.requestedBy, f.owner);
  assert.equal((await f.order.get()).data().status, "ACCEPTED");
  const time = refund.updatedAt;
  assert.deepEqual(await f.service.startRefund(f.owner, f.orderId), { status: "CONFIRMED" });
  assert.deepEqual((await f.refund.get()).data().updatedAt, time);
  assert.equal(f.refunds.size, 1);
});

for (const [providerStatus, status] of [
  ["pending", "PENDING"], ["requires_action", "PENDING"],
  ["failed", "FAILED"], ["canceled", "FAILED"], ["unknown", "UNCERTAIN"],
]) {
  test(`provider refund ${providerStatus} stays ${status} without finalizing cancellation`, async () => {
    const f = await capturedRefundFixture();
    f.provider.refundStatus = providerStatus;
    assert.deepEqual(await f.service.startRefund(f.owner, f.orderId), { status });
    assert.equal((await f.order.get()).data().status, "ACCEPTED");
    assert.equal((await f.refund.get()).data().status, status);
    assert.equal(f.refunds.size, 1);
  });
}

test("a lost refund reply is reconciled with the same provider operation", async () => {
  const f = await capturedRefundFixture();
  f.dropRefundReply();
  assert.deepEqual(await f.service.startRefund(f.owner, f.orderId), { status: "CONFIRMED" });
  assert.deepEqual(await f.service.getRefundStatus(f.requester.localId, f.orderId), { status: "CONFIRMED" });
  assert.equal(f.refunds.size, 1);
  assert.equal(f.refundAttempts.length, 1);
  assert.equal(f.refundAttempts[0], (await f.refundOperation.get()).data().operationId);
});

test("a cached refund 500 is recovered by lookup before the retry window expires", async () => {
  const f = await capturedRefundFixture();
  f.provider.cacheRefundError = true;
  f.provider.hideRefunds = true;
  assert.deepEqual(await f.service.startRefund(f.owner, f.orderId), { status: "UNCERTAIN" });
  const operation = (await f.refundOperation.get()).data();
  f.provider.hideRefunds = false;
  assert.deepEqual(await f.service.getRefundStatus(f.requester.localId, f.orderId), { status: "CONFIRMED" });
  assert.equal(f.refunds.size, 1);
  assert.deepEqual(f.refundAttempts, [operation.operationId, operation.operationId]);
  const recovered = (await f.refundOperation.get()).data();
  assert.equal(recovered.operationId, operation.operationId);
  assert.equal(recovered.reservedAt, operation.reservedAt);
  assert.equal(recovered.refundId, [...f.refunds.values()][0].id);
  assert.equal((await f.refund.get()).data().status, "CONFIRMED");
  assert.equal((await f.order.get()).data().status, "ACCEPTED");
});

function deferRefundLookup(provider) {
  const entered = Promise.withResolvers();
  const response = Promise.withResolvers();
  provider.findRefund = () => { entered.resolve(); return response.promise; };
  return { entered: entered.promise, finish: (result = null) => response.resolve(result) };
}

for (const [providerStatus, status] of [["succeeded", "CONFIRMED"], ["failed", "FAILED"]]) {
  test(`a webhook's ${status} result wins over an empty in-flight lookup`, async () => {
    const f = await capturedRefundFixture();
    f.provider.refundStatus = providerStatus;
    f.provider.cacheRefundError = true;
    f.provider.hideRefunds = true;
    await f.service.startRefund(f.owner, f.orderId);
    const lookup = deferRefundLookup(f.provider);
    const pending = f.service.getRefundStatus(f.requester.localId, f.orderId);
    await lookup.entered;
    const result = { ...[...f.refunds.values()][0], status: providerStatus };
    assert.equal(await f.service.reconcileRefund(result), status);
    const settled = (await f.refund.get()).data();
    const operation = (await f.refundOperation.get()).data();
    lookup.finish();
    assert.deepEqual(await pending, { status });
    assert.deepEqual((await f.refund.get()).data(), settled);
    assert.deepEqual((await f.refundOperation.get()).data(), operation);
    assert.equal(f.refunds.size, 1);
  });
}

for (const returnsOldRefund of [false, true]) {
  test(`a stale lookup returning ${returnsOldRefund ? "the old refund" : "nothing"} aborts after replacement`, async () => {
    const f = await capturedRefundFixture();
    f.provider.refundStatus = "failed";
    f.provider.cacheRefundError = true;
    f.provider.hideRefunds = true;
    await f.service.startRefund(f.owner, f.orderId);
    const lookup = deferRefundLookup(f.provider);
    const pending = f.service.getRefundStatus(f.owner, f.orderId);
    await lookup.entered;
    const oldRefund = structuredClone([...f.refunds.values()][0]);
    assert.equal(await f.service.reconcileRefund(oldRefund), "FAILED");
    f.provider.cacheRefundError = false;
    f.provider.refundStatus = "pending";
    assert.deepEqual(await f.service.startRefund(f.owner, f.orderId), { status: "PENDING" });
    const replacement = (await f.refundOperation.get()).data();
    const refund = (await f.refund.get()).data();
    lookup.finish(returnsOldRefund ? oldRefund : null);
    await assert.rejects(pending, { code: "aborted" });
    assert.deepEqual((await f.refundOperation.get()).data(), replacement);
    assert.deepEqual((await f.refund.get()).data(), refund);
    assert.equal(f.refunds.size, 2);
  });
}

test("a failed lookup after an ambiguous refund create preserves uncertainty", async () => {
  const f = await capturedRefundFixture();
  f.provider.failBeforeRefund = true;
  f.provider.findRefund = async () => { throw new Error("Refund lookup unavailable"); };
  await assert.rejects(f.service.startRefund(f.owner, f.orderId), /Refund lookup unavailable/);
  assert.equal((await f.refund.get()).data().status, "UNCERTAIN");
  assert.equal((await f.refundOperation.get()).data().refundId, undefined);
  assert.equal(f.refunds.size, 0);
  assert.equal(f.refundAttempts.length, 1);
});

for (const field of ["commandoPaymentOperationId", "commandoOrderId", "commandoOperationId"]) {
  test(`a mismatched lookup ${field} cannot confirm a cached-error refund`, async () => {
    const f = await capturedRefundFixture();
    f.provider.cacheRefundError = true;
    const findRefund = f.provider.findRefund.bind(f.provider);
    f.provider.findRefund = async (...args) => {
      const result = await findRefund(...args);
      return { ...result, metadata: { ...result.metadata, [field]: "wrong-capture" } };
    };
    await assert.rejects(f.service.startRefund(f.owner, f.orderId), { code: "data-loss" });
    assert.equal((await f.refund.get()).data().status, "UNCERTAIN");
    assert.equal((await f.refundOperation.get()).data().refundId, undefined);
    assert.equal(f.refunds.size, 1);
  });
}

test("expired refund idempotency keys use provider lookup without another creation", async () => {
  const f = await capturedRefundFixture();
  f.dropRefundReply();
  f.provider.hideRefunds = true;
  assert.deepEqual(await f.service.startRefund(f.owner, f.orderId), { status: "UNCERTAIN" });
  f.advance(24);
  f.provider.hideRefunds = false;
  assert.deepEqual(await f.service.getRefundStatus(f.owner, f.orderId), { status: "CONFIRMED" });
  assert.equal(f.refundAttempts.length, 1);
});

test("an expired unconfirmed refund never assumes absence or creates a second operation", async () => {
  const f = await capturedRefundFixture();
  f.provider.failBeforeRefund = true;
  assert.deepEqual(await f.service.startRefund(f.owner, f.orderId), { status: "UNCERTAIN" });
  const operation = (await f.refundOperation.get()).data();
  assert.deepEqual(await f.service.getRefundStatus(f.owner, f.orderId), { status: "UNCERTAIN" });
  assert.deepEqual((await f.refundOperation.get()).data(), operation);
  f.advance(24);
  f.provider.failBeforeRefund = false;
  assert.deepEqual(await f.service.getRefundStatus(f.owner, f.orderId), { status: "UNCERTAIN" });
  assert.deepEqual(f.refundAttempts, [operation.operationId, operation.operationId]);
  assert.equal(f.refunds.size, 0);
});

test("a definitive failed refund retries with stable public identity and fences old events", async () => {
  const f = await capturedRefundFixture();
  f.provider.refundStatus = "failed";
  assert.deepEqual(await f.service.startRefund(f.owner, f.orderId), { status: "FAILED" });
  const old = structuredClone([...f.refunds.values()][0]);
  f.provider.refundStatus = "succeeded";
  assert.deepEqual(await f.service.startRefund(f.owner, f.orderId), { status: "CONFIRMED" });
  assert.equal(f.refunds.size, 2);
  assert.equal((await f.refund.get()).data().operationId, "refund-" + f.orderId);
  assert.equal(await f.service.reconcileRefund(old), null);
  assert.equal((await f.refund.get()).data().status, "CONFIRMED");
});

test("refund reconciliation rejects mismatched totals, currency, capture and identity", async () => {
  const f = await capturedRefundFixture();
  f.provider.refundStatus = "pending";
  await f.service.startRefund(f.owner, f.orderId);
  const original = structuredClone([...f.refunds.values()][0]);
  const success = { ...original, status: "succeeded" };
  for (const invalid of [
    { ...success, amount: f.amount + 1 }, { ...success, currency: "usd" },
    { ...success, payment_intent: "pi_other" }, { ...success, livemode: true },
    { ...success, metadata: { ...success.metadata, commandoOperationId: "other" } },
    { ...success, metadata: { ...success.metadata, commandoPaymentOperationId: "other" } },
  ]) assert.equal(await f.service.reconcileRefund(invalid), null);
  assert.equal((await f.refund.get()).data().status, "PENDING");
  assert.equal(await f.service.reconcileRefund(success), "CONFIRMED");
  const time = (await f.refund.get()).data().updatedAt;
  assert.equal(await f.service.reconcileRefund(original), "CONFIRMED");
  assert.deepEqual((await f.refund.get()).data().updatedAt, time);
  assert.equal((await clientRead("stripeRefunds/" + f.orderId, f.requester.idToken)).status, 403);
});


test("the signed refund webhook confirms once and rejects unsigned delivery", async () => {
  const f = await capturedRefundFixture();
  f.provider.refundStatus = "pending";
  await f.service.startRefund(f.owner, f.orderId);
  const result = { ...structuredClone([...f.refunds.values()][0]), status: "succeeded" };
  const payload = JSON.stringify({ id: "evt_refund_fixture", livemode: false,
    type: "refund.updated", data: { object: result } });
  const Stripe = require("stripe");
  const signature = Stripe.webhooks.generateTestHeaderString({ payload, secret: process.env.STRIPE_WEBHOOK_SECRET });
  const post = (sig) => fetch(`http://${functionsHost}/${project}/europe-west6/stripePaymentWebhook`, {
    method: "POST", headers: { "Content-Type": "application/json", "Stripe-Signature": sig }, body: payload,
  });
  assert.equal((await post("invalid")).status, 400);
  assert.equal((await f.refund.get()).data().status, "PENDING");
  assert.equal((await post(signature)).status, 204);
  const confirmed = (await f.refund.get()).data();
  assert.equal(confirmed.status, "CONFIRMED");
  assert.equal((await post(signature)).status, 204);
  assert.deepEqual((await f.refund.get()).data().updatedAt, confirmed.updatedAt);
});

async function pendingNegotiation() {
  const f = await fixture();
  await f.order.update({ status: "PENDING", agreedTerms: FieldValue.delete() });
  const trip = db.collection("trips").doc((await f.order.get()).data().tripId);
  const offer = db.collection("orderOffers").doc(f.orderId);
  const event = (type) => db.collection("orderEvents").doc(f.orderId + "_" + type);
  const accept = { orderId: f.orderId, operationId: randomUUID(), expectedRevision: 0, decision: "ACCEPT" };
  const proposal = { orderId: f.orderId, operationId: randomUUID(), expectedRevision: 0,
    terms: { feeCents: 400, location: "Rolex Learning Center", atMillis: Date.now() + 7200_000 } };
  return { ...f, trip, offer, event, accept, proposal };
}

async function negotiationState(f) {
  const docs = await db.getAll(f.order, f.offer, f.trip, f.payment, f.operation,
    db.collection("refunds").doc(f.orderId), f.event("ORDER_ACCEPTED"), f.event("ORDER_REJECTED"));
  const receipts = await f.offer.collection("operations").get();
  return [...docs.map((doc) => doc.data()), receipts.docs.map((doc) => [doc.id, doc.data()])];
}

// AI assistance: OpenAI Codex. Negotiation minimum and legacy recovery (#790).
function counterAt(f, feeCents, expectedRevision = 0) {
  return { ...f.proposal, operationId: randomUUID(), expectedRevision,
    terms: { ...f.proposal.terms, feeCents } };
}

for (const requester of [false, true]) {
  const actor = requester ? "requester after a higher offer" : "trip owner";
  test(`fee floor rejects one cent below and permits the original fee for the ${actor}`, async () => {
    const f = await pendingNegotiation();
    if (requester) await negotiateOrder(db, f.owner, f.proposal, "propose");
    const uid = requester ? f.requester.localId : f.owner;
    const revision = requester ? 1 : 0;
    const before = await negotiationState(f);
    await assert.rejects(negotiateOrder(db, uid, counterAt(f, 274, revision), "propose"),
      { code: "invalid-argument" });
    assert.deepEqual(await negotiationState(f), before);
    const exact = counterAt(f, 275, revision);
    await negotiateOrder(db, uid, exact, "propose");
    const saved = await negotiationState(f);
    assert.equal(saved[0].revision, revision + 1);
    assert.equal(saved[1].feeCents, 275);
    await negotiateOrder(db, uid, exact, "propose");
    assert.deepEqual(await negotiationState(f), saved);
  });
}

test("the proposal callable rejects a verified requester below the fee floor", async () => {
  assert.match(functionsHost ?? "", /^(127\.0\.0\.1|localhost):\d+$/);
  const f = await pendingNegotiation();
  const { idToken } = await verifiedSignIn(f.requester);
  await negotiateOrder(db, f.owner, f.proposal, "propose");
  const before = await negotiationState(f);
  const response = await fetch(`http://${functionsHost}/${project}/europe-west6/proposeOrderTerms`, {
    method: "POST",
    headers: { Authorization: "Bearer " + idToken, "Content-Type": "application/json" },
    body: JSON.stringify({ data: counterAt(f, 274, 1) }),
  });
  assert.equal(response.status, 400);
  assert.equal((await response.json()).error.status, "INVALID_ARGUMENT");
  assert.deepEqual(await negotiationState(f), before);
});

test("fee floor allows free delivery on a zero commission order", async () => {
  const f = await pendingNegotiation();
  await f.order.update({ commissionCents: 0 });
  await negotiateOrder(db, f.owner, counterAt(f, 0), "propose");
  await negotiateOrder(db, f.requester.localId, { ...f.accept, expectedRevision: 1 }, "respond");
  assert.equal((await f.order.get()).data().agreedTerms.totalCents, 1000);
});

async function legacyLowOffer() {
  const f = await pendingNegotiation();
  await f.order.update({ revision: 1 });
  await f.trip.update({ capacity: 1, acceptedOrderCount: 0 });
  await f.offer.set({ revision: 1, proposerId: f.owner, status: "OPEN", feeCents: 274,
    location: "EPFL", at: Timestamp.fromMillis(f.proposal.terms.atMillis) });
  return f;
}

test("fee floor blocks legacy acceptance without reserving capacity and allows replacement", async () => {
  const f = await legacyLowOffer();
  const before = await negotiationState(f);
  await assert.rejects(negotiateOrder(db, f.requester.localId,
    { ...f.accept, expectedRevision: 1 }, "respond"), { code: "failed-precondition" });
  assert.deepEqual(await negotiationState(f), before);
  await negotiateOrder(db, f.requester.localId, counterAt(f, 300, 1), "propose");
  const [order, offer] = await negotiationState(f);
  assert.equal(order.revision, 2);
  assert.equal(offer.feeCents, 300);
});

test("a persisted offer cannot bypass a malformed commission through numeric coercion", async () => {
  const f = await legacyLowOffer();
  await f.order.update({ commissionCents: "100" });
  const before = await negotiationState(f);
  await assert.rejects(negotiateOrder(db, f.requester.localId, counterAt(f, 300, 1), "propose"),
    { code: "failed-precondition" });
  assert.deepEqual(await negotiationState(f), before);
});

test("a higher edited minimum preserves exact replay but rejects stale and fresh low proposals", async () => {
  const f = await pendingNegotiation();
  await negotiateOrder(db, f.owner, f.proposal, "propose");
  await f.order.update({ revision: 2, commissionCents: 450 });
  const before = await negotiationState(f);
  assert.deepEqual(await negotiateOrder(db, f.owner, f.proposal, "propose"), {});
  await assert.rejects(negotiateOrder(db, f.owner, counterAt(f, 400), "propose"), { code: "aborted" });
  await assert.rejects(negotiateOrder(db, f.owner, counterAt(f, 400, 2), "propose"),
    { code: "invalid-argument" });
  assert.deepEqual(await negotiationState(f), before);
});

test("fee floor still allows declining an old low offer", async () => {
  const f = await legacyLowOffer();
  await negotiateOrder(db, f.requester.localId,
    { ...f.accept, expectedRevision: 1, decision: "REJECT" }, "respond");
  const [order, offer, trip] = await negotiationState(f);
  assert.equal(order.status, "REJECTED");
  assert.equal(offer.status, "DECLINED");
  assert.equal(trip.openOrderCount, 0);
});

test("fee floor follows an edit racing an otherwise valid proposal", async () => {
  const f = await pendingNegotiation();
  const [result] = await Promise.all([
    negotiateOrder(db, f.owner, counterAt(f, 275), "propose").then(() => "saved", (error) => {
      assert.equal(error.code, "aborted");
      return "stale";
    }),
    db.runTransaction(async (tx) => {
      const { revision = 0 } = (await tx.get(f.order)).data();
      tx.update(f.order, { revision: revision + 1, commissionCents: 350 });
    }),
  ]);
  const before = await negotiationState(f);
  const [order, offer] = before;
  assert.equal(order.commissionCents, 350);
  assert.equal(order.revision, result === "saved" ? 2 : 1);
  if (offer) assert.ok(offer.revision < order.revision);
  await assert.rejects(negotiateOrder(db, f.owner, counterAt(f, 349, order.revision), "propose"),
    { code: "invalid-argument" });
  assert.deepEqual(await negotiationState(f), before);
});

function assertPaymentDeadline(order, beforeAcceptanceMs) {
  assert.ok(order.paymentDueAt instanceof Timestamp);
  const acceptedAtMs = order.paymentDueAt.toMillis() - 30 * 60_000;
  assert.ok(acceptedAtMs >= beforeAcceptanceMs && acceptedAtMs <= Date.now());
}

test("direct acceptance persists the same agreement, offer, commission, event and receipt", async () => {
  const f = await pendingNegotiation();
  const at = (await f.trip.get()).data().scheduledAt;
  const beforeAcceptanceMs = Date.now();
  await negotiateOrder(db, f.owner, f.accept, "respond");
  const [order, offer, trip, payment, operation, refund, event, rejected, receipts] =
    await negotiationState(f);
  const terms = { revision: 0, proposerId: f.requester.localId, feeCents: 275, location: "EPFL", at };
  assert.deepEqual(order.agreedTerms, { ...terms, acceptedBy: f.owner, totalCents: 1275 });
  assert.deepEqual(offer, { ...terms, status: "AGREED" });
  assert.equal(order.commissionCents, 275);
  assert.equal(order.status, "ACCEPTED");
  assert.equal(order.paymentProvider, "stripe");
  assertPaymentDeadline(order, beforeAcceptanceMs);
  assert.equal(trip.openOrderCount, 1);
  assert.ok(event.occurredAt instanceof Timestamp);
  assert.deepEqual(event, { orderId: f.orderId, recipientId: f.requester.localId,
    type: "ORDER_ACCEPTED", occurredAt: event.occurredAt });
  assert.deepEqual(receipts, [[f.accept.operationId, {
    signature: JSON.stringify([f.owner, "respond", 0, "ACCEPT"]),
  }]]);
  assert.deepEqual([payment, operation, refund, rejected], Array(4).fill(undefined));
});

test("the last trip place is reserved once using the default return handoff", async () => {
  const first = await fixture();
  const second = await fixture();
  const returnAt = Timestamp.fromMillis(Date.now() + 7200_000);
  await Promise.all([
    first.trip.update({ capacity: 1, acceptedOrderCount: 0, returnAt,
      handoffLocation: { name: "Rolex Learning Center" } }),
    first.order.update({ status: "PENDING", agreedTerms: FieldValue.delete() }),
    second.order.update({ tripId: first.tripId, status: "PENDING", agreedTerms: FieldValue.delete() }),
  ]);
  const accept = (f) => negotiateOrder(db, first.owner, {
    orderId: f.orderId, operationId: randomUUID(), expectedRevision: 0, decision: "ACCEPT",
  }, "respond");

  const outcomes = await Promise.allSettled([accept(first), accept(second)]);

  assert.equal(outcomes.filter((it) => it.status === "fulfilled").length, 1);
  assert.equal(outcomes.filter((it) => it.reason?.code === "resource-exhausted").length, 1);
  assert.equal((await first.trip.get()).data().acceptedOrderCount, 1);
  const accepted = await Promise.all([first.order.get(), second.order.get()]);
  const agreement = accepted.map((it) => it.data()).find((it) => it.status === "ACCEPTED").agreedTerms;
  assert.equal(agreement.location, "Rolex Learning Center");
  assert.equal(agreement.at.toMillis(), returnAt.toMillis());
});

for (const requesterCounters of [false, true]) {
  test(`a ${requesterCounters ? "requester" : "Commando"} counteroffer can be accepted only by the other participant`, async () => {
    const f = await pendingNegotiation();
    await negotiateOrder(db, f.owner, f.proposal, "propose");
    const requester = f.requester.localId;
    if (requesterCounters) {
      await negotiateOrder(db, requester, { ...f.proposal, expectedRevision: 1,
        operationId: randomUUID(), terms: { ...f.proposal.terms, feeCents: 325 } }, "propose");
    }
    const [proposer, accepter, revision, fee] = requesterCounters
      ? [requester, f.owner, 2, 325] : [f.owner, requester, 1, 400];
    const accept = { ...f.accept, expectedRevision: revision };
    const before = await negotiationState(f);
    await assert.rejects(negotiateOrder(db, proposer, accept, "respond"), { code: "permission-denied" });
    assert.deepEqual(await negotiationState(f), before);
    assert.equal(before[0].paymentDueAt, undefined);
    const beforeAcceptanceMs = Date.now();
    await negotiateOrder(db, accepter, accept, "respond");
    const order = (await f.order.get()).data();
    assertPaymentDeadline(order, beforeAcceptanceMs);
    assert.deepEqual(order.agreedTerms, { revision, proposerId: proposer, acceptedBy: accepter,
      feeCents: fee, location: f.proposal.terms.location, at: Timestamp.fromMillis(f.proposal.terms.atMillis),
      totalCents: 1000 + fee });
    assert.equal(order.commissionCents, fee);
    assert.equal((await f.event("ORDER_ACCEPTED").get()).data().recipientId, proposer);
  });
}

test("a requester edit supersedes a valid older offer and fences its stale decision", async () => {
  const f = await pendingNegotiation();
  await negotiateOrder(db, f.owner, f.proposal, "propose");
  await f.order.update({ revision: 2, commissionCents: 300 });
  const before = await negotiationState(f);
  await assert.rejects(negotiateOrder(db, f.requester.localId, { ...f.accept, expectedRevision: 1 },
    "respond"), { code: "aborted" });
  assert.deepEqual(await negotiationState(f), before);
  await negotiateOrder(db, f.owner, { ...f.accept, expectedRevision: 2 }, "respond");
  const { agreedTerms } = (await f.order.get()).data();
  assert.deepEqual(agreedTerms, { revision: 2, proposerId: f.requester.localId, acceptedBy: f.owner,
    feeCents: 300, totalCents: 1300, location: "EPFL", at: (await f.trip.get()).data().scheduledAt });
});

for (const [field, value] of [
  ["proposerId", "outsider"], ["revision", "0"], ["revision", 1], ["status", "DECLINED"],
  ["feeCents", 2_147_483_648], ["location", " "], ["at", "tomorrow"], ["extra", true],
]) {
  test(`a stored offer with ${field}=${JSON.stringify(value)} cannot be accepted`, async () => {
    const f = await pendingNegotiation();
    await f.offer.set({ revision: 0, proposerId: f.requester.localId, status: "OPEN",
      feeCents: 275, location: "EPFL", at: (await f.trip.get()).data().scheduledAt, [field]: value });
    const before = await negotiationState(f);
    await assert.rejects(negotiateOrder(db, f.owner, f.accept, "respond"), { code: "failed-precondition" });
    assert.deepEqual(await negotiationState(f), before);
  });
}

test("a newer requester revision cannot hide a malformed older OPEN offer", async () => {
  const f = await pendingNegotiation();
  await negotiateOrder(db, f.owner, f.proposal, "propose");
  await f.order.update({ revision: 2 });
  await f.offer.update({ proposerId: f.outsider });
  const before = await negotiationState(f);
  await assert.rejects(negotiateOrder(db, f.owner, { ...f.accept, expectedRevision: 2 }, "respond"),
    { code: "failed-precondition" });
  assert.deepEqual(await negotiationState(f), before);
});

test("a counteroffer cannot schedule handoff before the trip", async () => {
  const f = await pendingNegotiation();
  const before = await negotiationState(f);
  const atMillis = (await f.trip.get()).data().scheduledAt.toMillis() - 1;
  await assert.rejects(negotiateOrder(db, f.owner, { ...f.proposal,
    terms: { ...f.proposal.terms, atMillis } }, "propose"), { code: "invalid-argument" });
  assert.deepEqual(await negotiationState(f), before);
});

for (const [name, orderPatch, code] of [
  ["malformed order revision", { revision: null }, "failed-precondition"],
  ["already frozen pending agreement", { agreedTerms: {} }, "failed-precondition"],
  ["an existing payment deadline", { paymentDueAt: Timestamp.now() }, "failed-precondition"],
  ["expired handoff", {}, "aborted"],
]) {
  test(`a pending order with ${name} rejects without a write`, async () => {
    const f = await pendingNegotiation();
    if (name === "expired handoff") await f.trip.update({ scheduledAt: Timestamp.fromMillis(1000) });
    else await f.order.update(orderPatch);
    const before = await negotiationState(f);
    await assert.rejects(negotiateOrder(db, f.owner, f.accept, "respond"), { code });
    assert.deepEqual(await negotiationState(f), before);
  });
}

test("only a persisted participant can accept an offer", async () => {
  const f = await pendingNegotiation();
  const before = await negotiationState(f);
  await assert.rejects(negotiateOrder(db, f.outsider, f.accept, "respond"), { code: "permission-denied" });
  assert.deepEqual(await negotiationState(f), before);
});

test("exact proposal replay leaves the revision, offer and receipt unchanged", async () => {
  const f = await pendingNegotiation();
  const receipt = f.offer.collection("operations").doc(f.proposal.operationId);
  await negotiateOrder(db, f.owner, f.proposal, "propose");
  const before = await db.getAll(f.order, f.offer, receipt);
  assert.ok(before.every((doc) => doc.exists));
  assert.equal(before[0].data().revision, 1);
  assert.deepEqual(await negotiateOrder(db, f.owner, f.proposal, "propose"), {});
  const after = await db.getAll(f.order, f.offer, receipt);
  assert.deepEqual(after.map((doc) => [doc.data(), doc.updateTime]),
    before.map((doc) => [doc.data(), doc.updateTime]));
});

test("a completed acceptance replays exactly and rejects conflicting receipt reuse", async () => {
  const f = await pendingNegotiation();
  await negotiateOrder(db, f.owner, f.accept, "respond");
  const accepted = await negotiationState(f);
  const acceptedWriteTime = (await f.order.get()).updateTime;
  await assert.rejects(negotiateOrder(db, f.outsider, f.accept, "respond"), { code: "permission-denied" });
  assert.deepEqual(await negotiateOrder(db, f.owner, f.accept, "respond"), {});
  assert.deepEqual((await f.order.get()).updateTime, acceptedWriteTime);
  assert.deepEqual(await negotiationState(f), accepted);
  await assert.rejects(negotiateOrder(db, f.owner, { ...f.accept, decision: "REJECT" }, "respond"),
    { code: "invalid-argument" });
  assert.deepEqual(await negotiationState(f), accepted);
});

test("concurrent opposite decisions commit exactly one complete outcome", async () => {
  const f = await pendingNegotiation();
  const reject = { ...f.accept, operationId: randomUUID(), decision: "REJECT" };
  const results = await Promise.allSettled([f.accept, reject].map((input) =>
    negotiateOrder(db, f.owner, input, "respond")));
  const [winner] = results.flatMap((result, index) => result.status === "fulfilled" ? [index] : []);
  assert.ok(winner === 0 || winner === 1);
  const loser = results[1 - winner];
  assert.equal(loser.status, "rejected");
  assert.equal(loser.reason.code, "aborted");
  const [order, offer, trip, , , , accepted, rejected, receipts] = await negotiationState(f);
  assert.equal(order.status, winner === 0 ? "ACCEPTED" : "REJECTED");
  assert.equal(offer.status, winner === 0 ? "AGREED" : "DECLINED");
  assert.equal(order.agreedTerms?.totalCents, winner === 0 ? 1275 : undefined);
  assert.equal(trip.openOrderCount, winner === 0 ? 1 : 0);
  assert.deepEqual([accepted?.type, rejected?.type],
    winner === 0 ? ["ORDER_ACCEPTED", undefined] : [undefined, "ORDER_REJECTED"]);
  assert.deepEqual(receipts.map(([id]) => id), [[f.accept, reject][winner].operationId]);
});

test("an existing decision event prevents all acceptance writes", async () => {
  const f = await pendingNegotiation();
  await f.event("ORDER_ACCEPTED").create({ sentinel: true });
  const before = await negotiationState(f);
  await assert.rejects(negotiateOrder(db, f.owner, f.accept, "respond"), { code: 6 });
  assert.deepEqual(await negotiationState(f), before);
});

// AI assistance: OpenAI Codex. S10 checkout regressions (#716).
test("a restarted checkout recovers a lost response using the frozen negotiated total", async () => {
  const f = await pendingNegotiation();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  await negotiateOrder(db, f.owner, f.proposal, "propose");
  await negotiateOrder(db, f.requester.localId, { ...f.accept, expectedRevision: 1 }, "respond");
  f.dropNextResponse();
  await assert.rejects(f.start(), /Connection closed/);
  const reserved = (await f.operation.get()).data();
  const restarted = createPaymentService({ db, provider: f.provider, now: f.now });
  const resume = () => restarted.startPayment(f.requester.localId, f.orderId, "CARD");
  const [first, duplicate] = await Promise.all([resume(), resume()]);
  assert.deepEqual(first, duplicate);
  assert.equal(first.status, "PENDING");
  assert.equal(first.clientSecret, f.getIntent().client_secret);
  assert.ok(first.clientSecret);
  assert.equal(f.intents.size, 1);
  assert.equal(new Set(f.attempts).size, 1);
  assert.equal(f.getIntent().amount, 1400);
  assert.equal((await f.payment.get()).data().amountCents, 1400);
  assert.equal((await f.operation.get()).data().operationId, reserved.operationId);
  for (const uid of [f.owner, f.requester.localId]) {
    assert.deepEqual(await restarted.getPaymentStatus(uid, f.orderId), { status: "PENDING" });
  }
});

test("a delayed checkout reply cannot present an abandoned intent after its replacement", { timeout: 15000 }, async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  let release;
  let entered;
  const waiting = new Promise((resolve) => { entered = resolve; });
  const blocked = new Promise((resolve) => { release = resolve; });
  const create = f.provider.createPayment.bind(f.provider);
  let first = true;
  f.provider.createPayment = async (...args) => {
    const intent = await create(...args);
    if (first) {
      first = false;
      entered();
      await blocked;
    }
    return intent;
  };
  const delayed = f.start();
  // Attach the rejection handler before releasing the held provider response.
  const rejected = assert.rejects(delayed, { code: "internal" });
  await waiting;
  try {
    const abandoned = (await f.operation.get()).data().operationId;
    assert.deepEqual(await f.service.cancelPayment(f.requester.localId, f.orderId), { status: "FAILED" });
    const resumed = await f.start();
    assert.equal(resumed.status, "PENDING");
    const replacement = (await f.operation.get()).data();
    assert.notEqual(replacement.operationId, abandoned);
    assert.equal(resumed.clientSecret, f.intents.get(replacement.operationId).client_secret);
    assert.ok(resumed.clientSecret);
    release();
    await rejected;
    assert.equal((await f.operation.get()).data().operationId, replacement.operationId);
    assert.equal((await f.payment.get()).data().status, "PENDING");
    assert.equal(f.intents.size, 2);
    assert.equal(f.intents.get(abandoned).status, "canceled");
    assert.equal(f.intents.get(replacement.operationId).status, "requires_payment_method");
  } finally {
    release();
  }
});

test("both participants observe processing and the same trusted confirmation after restart", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  await f.start();
  f.getIntent().status = "processing";
  const restarted = createPaymentService({ db, provider: f.provider, now: f.now });
  for (const uid of [f.owner, f.requester.localId]) {
    assert.deepEqual(await restarted.getPaymentStatus(uid, f.orderId), { status: "PENDING" });
  }
  Object.assign(f.getIntent(), { status: "succeeded", amount_received: f.amount });
  await restarted.reconcilePayment(f.getIntent(), true);
  const confirmed = await f.payment.get();
  await Promise.all([restarted.reconcilePayment(f.getIntent(), true),
    f.service.reconcilePayment(f.getIntent(), true)]);
  assert.deepEqual((await f.payment.get()).updateTime, confirmed.updateTime);
  for (const uid of [f.owner, f.requester.localId]) {
    assert.deepEqual(await restarted.getPaymentStatus(uid, f.orderId), { status: "CONFIRMED" });
  }
  assert.equal((await f.start()).clientSecret, null);
  assert.deepEqual((await f.payment.get()).updateTime, confirmed.updateTime);
  assert.equal(f.attempts.length, 1);
  assert.equal(f.intents.size, 1);
});

test("a versioned counteroffer payment resumes using its frozen total and original intent", async () => {
  const f = await pendingNegotiation();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  await negotiateOrder(db, f.owner, f.proposal, "propose");
  await negotiateOrder(db, f.requester.localId, { ...f.accept, expectedRevision: 1 }, "respond");
  const initial = await f.start();
  const reservation = (await f.operation.get()).data();
  assert.equal(reservation.termsRevision, 1);
  assert.equal(reservation.amountCents, 1400);
  assert.equal((await f.payment.get()).data().amountCents, 1400);
  assert.deepEqual(await f.start(), initial);
  assert.deepEqual((await f.operation.get()).data(), reservation);
  assert.deepEqual(f.attempts, [reservation.operationId]);
});

for (const [status, knownIntent] of [["PENDING", true], ["PENDING", false], ["UNCERTAIN", false]]) {
  test(`an unversioned ${status} reservation with ${knownIntent ? "a known" : "no"} intent blocks checkout`, async () => {
    const f = await fixture();
    await f.service.startOnboarding(f.owner, "commando@example.test");
    await f.start();
    await f.operation.update({ termsRevision: FieldValue.delete() });
    if (!knownIntent) {
      await f.operation.update({ intentId: FieldValue.delete() });
      await f.order.update({ agreedTerms: FieldValue.delete() });
    }
    await f.payment.update({ status });
    const refs = [f.order, f.payment, f.operation];
    const before = (await db.getAll(...refs)).map((doc) => [doc.data(), doc.updateTime]);
    f.provider.getPayment = async () => assert.fail("Blocked checkout looked up a provider intent");
    f.provider.createPayment = async () => assert.fail("Blocked checkout created a provider intent");
    f.provider.cancelPayment = async () => assert.fail("Unknown intent reached the provider");
    await assert.rejects(f.start(), { code: "failed-precondition", message: /needs recovery/ });
    if (!knownIntent) {
      await assert.rejects(f.service.cancelPayment(f.requester.localId, f.orderId),
        { code: "unavailable", message: /Contact support/ });
      assert.deepEqual(await f.service.getPaymentStatus(f.owner, f.orderId), { status });
    }
    assert.deepEqual((await db.getAll(...refs)).map((doc) => [doc.data(), doc.updateTime]), before);
  });
}

test("the requester can cancel an unversioned reservation with a known intent", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  await f.start();
  await f.operation.update({ termsRevision: FieldValue.delete() });
  await f.order.update({ agreedTerms: FieldValue.delete() });
  const reservation = (await f.operation.get()).data();
  assert.deepEqual(await f.service.cancelPayment(f.requester.localId, f.orderId), { status: "FAILED" });
  assert.equal(f.getIntent().status, "canceled");
  assert.deepEqual(await f.service.getPaymentStatus(f.owner, f.orderId), { status: "FAILED" });
  await assert.rejects(f.start(), { code: "failed-precondition" });
  assert.deepEqual((await f.operation.get()).data(), { ...reservation, abandoned: true });
  assert.deepEqual(f.attempts, [reservation.operationId]);
});

for (const [document, field, value] of [
  ["order", "tripId", "invalid/path"], ["order", "agreedTerms.proposerId", "outsider"],
  ["order", "agreedTerms.acceptedBy", "outsider"], ["order", "agreedTerms.revision", 1],
  ["order", "agreedTerms.feeCents", -1], ["order", "commissionCents", 276],
  ["order", "agreedTerms.location", "x".repeat(1001)], ["order", "agreedTerms.at", Timestamp.fromMillis(0)],
  ["order", "agreedTerms.totalCents", 1276], ["order", "agreedTerms.extra", true],
  ["operation", "termsRevision", 1], ["operation", "amountCents", 1276],
  ["payment", "amountCents", 1276], ["payment", "orderId", "other-order"],
  ["payment", "requesterId", "outsider"], ["operation", "method", "TWINT"],
]) {
  test(`versioned Stripe resume rejects inconsistent ${document}.${field} before provider access`, async () => {
    const f = await fixture();
    await f.service.startOnboarding(f.owner, "commando@example.test");
    await f.start();
    await f[document].update({ [field]: value });
    const before = (await db.getAll(f.order, f.operation, f.payment)).map((doc) => doc.data());
    f.provider.getPayment = async () => assert.fail("Rejected resume looked up the provider intent");
    await assert.rejects(f.start(), { code: "failed-precondition" });
    assert.equal(f.attempts.length, 1);
    assert.deepEqual((await db.getAll(f.order, f.operation, f.payment)).map((doc) => doc.data()), before);
  });
}

test("an accepted order without a frozen agreement cannot start a Stripe attempt", async () => {
  const f = await fixture();
  await f.order.update({ agreedTerms: FieldValue.delete() });
  await f.service.startOnboarding(f.owner, "commando@example.test");
  await assert.rejects(f.start(), { code: "failed-precondition" });
  assert.equal(f.intents.size, 0);
});

// AI assistance: OpenAI Codex. S10 refunds regressions (#717).
test("multiple item outcomes preserve quantity and fee and refund the exact captured difference", async () => {
  const f = await fixture();
  const capturedCents = 1875;
  await f.order.update({
    items: [
      { productId: "apple", name: "Apple", unitPriceCents: 500, quantity: 2 },
      { productId: "banana", name: "Banana", unitPriceCents: 200, quantity: 3 },
    ],
    "agreedTerms.totalCents": capturedCents,
  });
  await f.service.startOnboarding(f.owner, "commando@example.test");
  await f.start();
  Object.assign(f.getIntent(), { status: "succeeded", amount_received: capturedCents });
  await f.service.reconcilePayment(f.getIntent(), true);
  const key = (productId) => createHash("sha256").update(productId).digest("hex");
  await f.order.collection("replacementProposals").doc(key("apple")).set({
    productId: "apple", name: "Cheaper apple", unitPriceCents: 350, response: "ACCEPTED",
    proposedAt: Timestamp.now(), respondedAt: Timestamp.now(),
  });
  await f.order.collection("skippedItems").doc(key("banana")).set({
    productId: "banana", skippedAt: Timestamp.now(),
  });
  const restarted = createPaymentService({ db, provider: f.provider, now: f.now });
  const prepare = () => restarted.prepareHandoff(f.owner, f.orderId);
  assert.deepEqual(await Promise.all([prepare(), prepare()]),
    [{ status: "CONFIRMED" }, { status: "CONFIRMED" }]);
  const settlement = (await db.doc("orderSettlements/" + f.orderId).get()).data();
  assert.equal(settlement.capturedCents, capturedCents);
  assert.equal(settlement.finalAmountCents, 975); // 2 × 350 + unchanged 275 fee.
  assert.equal(settlement.refundedCents, 900);
  assert.equal(f.refunds.size, 1);
  assert.equal(new Set(f.refundAttempts).size, 1);
  assert.equal([...f.refunds.values()][0].amount, 900);
  await prepare();
  assert.equal(f.refunds.size, 1);
});

test("an unresolved handoff refund excludes concurrent cancellation without extra provider effects", async () => {
  const f = await capturedRefundFixture();
  await f.order.collection("replacementProposals").doc(createHash("sha256").update("apple").digest("hex")).set({
    productId: "apple", name: "Cheaper apple", unitPriceCents: 350, response: "ACCEPTED",
    proposedAt: Timestamp.now(), respondedAt: Timestamp.now(),
  });
  f.provider.refundStatus = "pending";
  await f.service.prepareHandoff(f.owner, f.orderId);
  const operation = (await db.doc("stripeHandoffRefunds/" + f.orderId).get()).data();
  const requests = await Promise.allSettled([
    f.service.startRefund(f.owner, f.orderId),
    f.service.prepareHandoff(f.owner, f.orderId),
    f.service.getRefundStatus(f.requester.localId, f.orderId),
  ]);
  assert.equal(requests[0].status, "rejected");
  assert.equal(requests[0].reason.code, "failed-precondition");
  assert.deepEqual(requests[1], { status: "fulfilled", value: { status: "PENDING" } });
  assert.deepEqual(requests[2], { status: "fulfilled", value: { status: null } });
  assert.equal((await f.refund.get()).exists, false);
  assert.equal((await f.refundOperation.get()).exists, false);
  assert.equal(f.refunds.size, 1);
  assert.equal(new Set(f.refundAttempts).size, 1);
  assert.equal((await db.doc("stripeHandoffRefunds/" + f.orderId).get()).data().operationId, operation.operationId);
});

test("restarted cancellation refunds only the remaining capture after a cheaper replacement", async () => {
  const f = await capturedRefundFixture();
  await f.order.collection("replacementProposals").doc(createHash("sha256").update("apple").digest("hex")).set({
    productId: "apple", name: "Cheaper apple", unitPriceCents: 350, response: "ACCEPTED",
    proposedAt: Timestamp.now(), respondedAt: Timestamp.now(),
  });
  await f.service.prepareHandoff(f.owner, f.orderId);
  f.dropRefundReply();
  f.provider.hideRefunds = true;
  assert.deepEqual(await f.service.startRefund(f.owner, f.orderId), { status: "UNCERTAIN" });
  const cancellation = (await f.refundOperation.get()).data();
  assert.equal((await f.refund.get()).data().amountCents, 975);
  f.advance(24);
  f.provider.hideRefunds = false;
  const restarted = createPaymentService({ db, provider: f.provider, now: f.now });
  await Promise.all([restarted.getRefundStatus(f.requester.localId, f.orderId),
    restarted.startRefund(f.owner, f.orderId)]);
  assert.equal((await f.refund.get()).data().status, "CONFIRMED");
  assert.equal((await f.refundOperation.get()).data().operationId, cancellation.operationId);
  assert.equal(f.refunds.size, 2);
  assert.equal(new Set(f.refundAttempts).size, 2);
  assert.equal([...f.refunds.values()].reduce((sum, refund) => sum + refund.amount, 0), f.amount);
  assert.equal((await f.order.get()).data().status, "ACCEPTED");
});

test("handoff freezes the captured total without creating a zero refund", async () => {
  const f = await capturedRefundFixture();
  await assert.rejects(f.service.prepareHandoff(f.requester.localId, f.orderId), { code: "permission-denied" });
  assert.deepEqual(await f.service.prepareHandoff(f.owner, f.orderId), { status: "CONFIRMED" });
  assert.equal(f.refunds.size, 0);
  const settlement = (await db.collection("orderSettlements").doc(f.orderId).get()).data();
  assert.equal(settlement.finalAmountCents, f.amount);
  assert.equal(settlement.refundedCents, 0);
  const finalEvent = db.doc(`orderEvents/${f.orderId}_ORDER_FINAL_AMOUNT`);
  const first = (await finalEvent.get()).data();
  assert.equal(first.recipientId, f.requester.localId);
  await f.service.prepareHandoff(f.owner, f.orderId);
  assert.deepEqual((await finalEvent.get()).data(), first);
  assert.equal((await db.doc(`orderEvents/${f.orderId}_ORDER_PARTIAL_REFUND`).get()).exists, false);
});

test("pending replacement blocks handoff; a cheaper answer refunds the difference once", async () => {
  const f = await capturedRefundFixture();
  const key = createHash("sha256").update("apple").digest("hex");
  const proposal = f.order.collection("replacementProposals").doc(key);
  await proposal.set({ productId: "apple", unitPriceCents: 350, response: "PENDING",
    proposedAt: Timestamp.now() });
  await assert.rejects(f.service.prepareHandoff(f.owner, f.orderId), { code: "failed-precondition",
    details: { reason: "REPLACEMENT_PENDING" } });
  await proposal.update({ response: "ACCEPTED" });
  f.provider.refundStatus = "pending";
  assert.deepEqual(await f.service.prepareHandoff(f.owner, f.orderId), { status: "PENDING" });
  const partialEvent = db.doc(`orderEvents/${f.orderId}_ORDER_PARTIAL_REFUND`);
  assert.equal((await partialEvent.get()).exists, false);
  await assert.rejects(f.service.startRefund(f.owner, f.orderId), { code: "failed-precondition" });
  const partial = [...f.refunds.values()][0];
  assert.equal(partial.amount, 300);
  partial.status = "succeeded";
  const duplicates = await Promise.all([f.service.prepareHandoff(f.owner, f.orderId),
    f.service.prepareHandoff(f.owner, f.orderId)]);
  assert.deepEqual(duplicates, [{ status: "CONFIRMED" }, { status: "CONFIRMED" }]);
  assert.equal(f.refunds.size, 1);
  const notification = (await partialEvent.get()).data();
  assert.equal(notification.recipientId, f.requester.localId);
  assert.equal(notification.type, "ORDER_PARTIAL_REFUND");
  await f.service.reconcileHandoffRefund(partial);
  assert.deepEqual((await partialEvent.get()).data(), notification);
  f.provider.refundStatus = "succeeded";
  assert.deepEqual(await f.service.startRefund(f.owner, f.orderId), { status: "CONFIRMED" });
  assert.equal((await f.refund.get()).data().amountCents, 975);
});

// #675: the same five minutes as REPLACEMENT_ANSWER_WINDOW_MINUTES and the rules deadline.
test("a pending replacement blocks handoff only within the requester's answer window", async () => {
  const window = 5 * 60 * 1000;
  const f = await capturedRefundFixture();
  const proposal = f.order.collection("replacementProposals").doc(createHash("sha256").update("apple").digest("hex"));
  await proposal.set({ productId: "apple", unitPriceCents: 350, response: "PENDING",
    proposedAt: Timestamp.fromMillis(f.now() - window + 1) });
  await assert.rejects(f.service.prepareHandoff(f.owner, f.orderId), { code: "failed-precondition",
    details: { reason: "REPLACEMENT_PENDING" } });
  await proposal.update({ proposedAt: Timestamp.fromMillis(f.now() - window) });
  assert.deepEqual(await f.service.prepareHandoff(f.owner, f.orderId), { status: "CONFIRMED" });
  assert.equal((await db.doc("orderSettlements/" + f.orderId).get()).data().finalAmountCents, 275);
});

for (const response of ["DECLINED", "PENDING"]) test(`all items skipped by ${response} publish the final fee and refund`, async () => {
  const f = await capturedRefundFixture();
  const key = createHash("sha256").update("apple").digest("hex");
  await f.order.collection("replacementProposals").doc(key).set({
    productId: "apple", unitPriceCents: 350, response, proposedAt: Timestamp.fromMillis(1),
  });
  assert.deepEqual(await f.service.prepareHandoff(f.owner, f.orderId), { status: "CONFIRMED" });
  const summary = (await db.doc("orderSettlements/" + f.orderId).get()).data();
  assert.equal(summary.finalAmountCents, 275);
  assert.equal(summary.refundedCents, 1000);
  for (const type of ["ORDER_FINAL_AMOUNT", "ORDER_PARTIAL_REFUND"]) {
    assert.equal((await db.doc(`orderEvents/${f.orderId}_${type}`).get()).data().recipientId, f.requester.localId);
  }
});

// #655: a "Skip it" item the Commando confirmed not buying is not charged at handoff.
test("a confirmed skipped item publishes the fee alone and refunds the item", async () => {
  const f = await capturedRefundFixture();
  const key = createHash("sha256").update("apple").digest("hex");
  await f.order.collection("skippedItems").doc(key).set({ productId: "apple", skippedAt: Timestamp.now() });
  assert.deepEqual(await f.service.prepareHandoff(f.owner, f.orderId), { status: "CONFIRMED" });
  const summary = (await db.doc("orderSettlements/" + f.orderId).get()).data();
  assert.equal(summary.finalAmountCents, 275);
  assert.equal(summary.refundedCents, 1000);
});

test("a skipped item that does not match its product or has a proposal blocks handoff", async () => {
  const key = createHash("sha256").update("apple").digest("hex");
  for (const proposal of [null, { productId: "apple", unitPriceCents: 350, response: "ACCEPTED",
    proposedAt: Timestamp.fromMillis(1) }]) {
    const f = await capturedRefundFixture();
    await f.order.collection("skippedItems").doc(key).set({
      productId: proposal ? "apple" : "pear", skippedAt: Timestamp.now() });
    if (proposal) await f.order.collection("replacementProposals").doc(key).set(proposal);
    await assert.rejects(f.service.prepareHandoff(f.owner, f.orderId), { code: "failed-precondition" });
    assert.equal((await db.doc("orderSettlements/" + f.orderId).get()).exists, false);
  }
});

test("only the requester can abandon a resumable payment and releases it after Stripe cancels", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  await f.start();
  await assert.rejects(f.service.cancelPayment(f.owner, f.orderId), { code: "permission-denied" });
  assert.deepEqual(await f.service.cancelPayment(f.requester.localId, f.orderId), { status: "FAILED" });
  assert.deepEqual(await f.service.getPaymentStatus(f.owner, f.orderId), { status: "FAILED" });
  await f.start();
  assert.equal(f.intents.size, 2);
});

test("unpaid expiry checks time and ownership and releases both trip counters once", async () => {
  const f = await fixture();
  const expire = (uid = f.owner) => expireUnpaidOrder(db, uid, f.orderId, f.now);
  await assert.rejects(expire(), { code: "failed-precondition" }); // historical order
  await f.order.update({ paymentDueAt: Timestamp.fromMillis(f.now() + 3_600_000) });
  await f.trip.update({ capacity: 2, acceptedOrderCount: 1 });
  await assert.rejects(expire(), { code: "failed-precondition" });
  f.advance(1);
  await assert.rejects(expire(f.requester.localId), { code: "permission-denied" });
  await Promise.all([expire(), expire()]);
  const closed = (await f.order.get()).data();
  const trip = (await f.trip.get()).data();
  assert.deepEqual([closed.status, closed.expiredUnpaid, trip.openOrderCount, trip.acceptedOrderCount],
    ["CANCELLED", true, 0, 0]);
  const event = (await db.doc(`orderEvents/${f.orderId}_ORDER_EXPIRED`).get()).data();
  assert.equal(event.recipientId, f.requester.localId);
  assert.equal(event.type, "ORDER_EXPIRED");
  assert.equal((await db.doc(`reliabilitySummaries/${f.owner}`).get()).exists, false);
});

// #670: focused invariants beyond the original single-order expiry scenario.
for (const offset of [-1, 0, 1]) {
  test(`unpaid expiry at deadline offset ${offset}ms uses the trusted clock`, async () => {
    const f = await fixture();
    const deadline = Timestamp.fromMillis(1_800_000);
    await f.order.update({ paymentDueAt: deadline });
    const before = (await db.getAll(f.order, f.trip)).map((doc) => doc.data());
    const expire = () => expireUnpaidOrder(db, f.owner, f.orderId, () => deadline.toMillis() + offset);
    if (offset < 0) {
      await assert.rejects(expire(), { code: "failed-precondition" });
      assert.deepEqual((await db.getAll(f.order, f.trip)).map((doc) => doc.data()), before);
    } else {
      await expire();
      const saved = (await f.order.get()).data();
      assert.equal(saved.status, "CANCELLED");
      assert.equal(saved.expiredUnpaid, true);
      assert.deepEqual(saved.paymentDueAt, deadline);
    }
  });
}

test("unpaid expiry and replay preserve an existing Commando reliability summary without writing it", async () => {
  const f = await fixture();
  const summary = db.doc(`reliabilitySummaries/${f.owner}`);
  await summary.set({ completedCount: 7, lateCancellationCount: 2 });
  await f.order.update({ paymentDueAt: Timestamp.fromMillis(f.now()) });
  const before = await summary.get();
  await expireUnpaidOrder(db, f.owner, f.orderId, f.now);
  await expireUnpaidOrder(db, f.owner, f.orderId, f.now);
  const after = await summary.get();
  assert.deepEqual(after.data(), before.data());
  assert.ok(after.updateTime.isEqual(before.updateTime));
});

for (const mode of ["sequential", "concurrent"]) {
  test(`unpaid expiry ${mode} retries release only the target reservation on a multi-order trip`, async () => {
    const f = await fixture();
    const otherAccepted = db.collection("orders").doc();
    const otherPending = db.collection("orders").doc();
    const stored = (await f.order.get()).data();
    const siblingRequester = randomUUID();
    const pending = { ...stored, requesterId: randomUUID(), status: "PENDING" };
    delete pending.agreedTerms;
    const siblings = [
      { ...stored, requesterId: siblingRequester,
        agreedTerms: { ...stored.agreedTerms, proposerId: siblingRequester } },
      pending,
    ];
    await Promise.all([
      f.order.update({ paymentDueAt: Timestamp.fromMillis(f.now()) }),
      f.trip.update({ capacity: 3, openOrderCount: 3, acceptedOrderCount: 2 }),
      otherAccepted.set(siblings[0]), otherPending.set(siblings[1]),
    ]);
    const expire = () => expireUnpaidOrder(db, f.owner, f.orderId, f.now);
    if (mode === "concurrent") {
      await Promise.all([expire(), expire(), expire()]);
    } else {
      await expire();
      await expire();
      await expire();
    }
    const trip = (await f.trip.get()).data();
    assert.equal(trip.openOrderCount, 2);
    assert.equal(trip.acceptedOrderCount, 1);
    assert.deepEqual((await db.getAll(otherAccepted, otherPending)).map((doc) => doc.data()), siblings);
    const events = await db.collection("orderEvents").where("orderId", "==", f.orderId).get();
    assert.equal(events.size, 1);
    assert.equal(events.docs[0].id, `${f.orderId}_ORDER_EXPIRED`);
    assert.equal(events.docs[0].data().recipientId, f.requester.localId);
    const beforeReplay = events.docs[0];
    await expire();
    const afterReplay = await beforeReplay.ref.get();
    assert.ok(afterReplay.updateTime.isEqual(beforeReplay.updateTime));
    assert.deepEqual((await f.trip.get()).data(), trip);
  });
}

test("both verified participants read the same terminal state after the expiry callable", async () => {
  assert.match(functionsHost, /^(127\.0\.0\.1|localhost):\d+$/);
  const f = await fixture();
  const [owner, requesterAccount] = await Promise.all([
    signIn().then(verifiedSignIn), verifiedSignIn(f.requester),
  ]);
  await Promise.all([
    f.trip.update({ ownerId: owner.localId }),
    f.order.update({ paymentDueAt: Timestamp.fromMillis(f.now()), "agreedTerms.acceptedBy": owner.localId }),
  ]);
  const read = async (token) => {
    const response = await clientRead(`orders/${f.orderId}`, token);
    assert.equal(response.status, 200);
    return (await response.json()).fields;
  };
  const tokens = [owner.idToken, requesterAccount.idToken];
  for (const token of tokens) assert.equal((await read(token)).status.stringValue, "ACCEPTED");
  const expired = await fetch(`http://${functionsHost}/${project}/europe-west6/expireUnpaidOrder`, {
    method: "POST",
    headers: { Authorization: "Bearer " + owner.idToken, "Content-Type": "application/json" },
    body: JSON.stringify({ data: { orderId: f.orderId } }),
  });
  assert.equal(expired.status, 200);
  const [commando, requester] = await Promise.all(tokens.map(read));
  assert.deepEqual(commando, requester);
  assert.equal(requester.status.stringValue, "CANCELLED");
  assert.equal(requester.expiredUnpaid.booleanValue, true);
});

test("both participants see a no-show report resolved after the order expires (#712)", async () => {
  const f = await fixture();
  const [owner, requesterAccount] = await Promise.all([
    signIn().then(verifiedSignIn), verifiedSignIn(f.requester),
  ]);
  await Promise.all([
    f.trip.update({ ownerId: owner.localId }),
    f.order.update({ paymentDueAt: Timestamp.fromMillis(f.now()), "agreedTerms.acceptedBy": owner.localId }),
  ]);
  const call = (name, token, data) => fetch(`http://${functionsHost}/${project}/europe-west6/${name}`, {
    method: "POST", headers: { Authorization: "Bearer " + token, "Content-Type": "application/json" },
    body: JSON.stringify({ data }),
  });
  const report = async (token) => {
    const response = await clientRead(`orderProblems/${f.orderId}`, token);
    assert.equal(response.status, 200);
    return (await response.json()).fields;
  };
  const reported = await call("reportOrderProblem", requesterAccount.idToken,
    { orderId: f.orderId, type: "NO_SHOW", description: "Nobody came" });
  assert.equal(reported.status, 200);
  assert.equal((await clientRead(`orderEvents/${f.orderId}_ORDER_PROBLEM`, owner.idToken)).status, 200);
  assert.equal((await report(owner.idToken)).status.stringValue, "OPEN");
  assert.equal((await call("expireUnpaidOrder", owner.idToken, { orderId: f.orderId })).status, 200);
  // The resolution trigger runs asynchronously in the Functions emulator.
  for (let i = 0; i < 50 && (await report(owner.idToken)).status.stringValue === "OPEN"; i++) {
    await new Promise((resolve) => setTimeout(resolve, 200));
  }
  const [commando, requester] = await Promise.all([owner.idToken, requesterAccount.idToken].map(report));
  assert.deepEqual(commando, requester);
  assert.equal(requester.status.stringValue, "RESOLVED");
  assert.equal(requester.resolution.stringValue, "ORDER_CANCELLED");
});

test("deadline prevents reservation during beneficiary verification and suppresses a delayed secret", async () => {
  for (const intercept of ["getBeneficiary", "createPayment"]) {
    const f = await fixture();
    await f.service.startOnboarding(f.owner, "owner@example.test");
    await f.order.update({ paymentDueAt: Timestamp.fromMillis(f.now() + 3_600_000) });
    const expire = () => expireUnpaidOrder(db, f.owner, f.orderId, f.now);
    const original = f.provider[intercept].bind(f.provider);
    f.provider[intercept] = async (...args) => {
      const result = await original(...args);
      f.advance(1);
      if (intercept === "getBeneficiary") await expire();
      return result;
    };
    await assert.rejects(f.start(), { details: { reason: "PAYMENT_DEADLINE_PASSED" } });
    assert.equal(f.attempts.length, intercept === "getBeneficiary" ? 0 : 1);
    if (intercept === "createPayment") {
      for (const status of ["PENDING", "UNCERTAIN", "CONFIRMED"]) {
        await f.payment.update({ status });
        await assert.rejects(expire(), { code: "failed-precondition" });
      }
      await f.payment.update({ status: "PENDING" });
      await f.service.cancelPayment(f.requester.localId, f.orderId);
      await assert.rejects(f.start(), { details: { reason: "PAYMENT_DEADLINE_PASSED" } });
    }
    await expire();
  }
});

test("the Commando recovers abandoned checkout at the deadline without requester action", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "owner@example.test");
  await f.order.update({ paymentDueAt: Timestamp.fromMillis(f.now() + 1_800_000) });
  await f.start();
  f.advance(0.5);
  await assert.rejects(f.service.getPaymentStatus(f.outsider, f.orderId), { code: "permission-denied" });
  assert.equal((await f.operation.get()).data().abandoned, undefined);
  assert.deepEqual(await f.service.getPaymentStatus(f.owner, f.orderId), { status: "FAILED" });
  assert.equal(f.getIntent().status, "canceled");
  await Promise.all([expireUnpaidOrder(db, f.owner, f.orderId, f.now), expireUnpaidOrder(db, f.owner, f.orderId, f.now)]);
  assert.equal((await f.trip.get()).data().openOrderCount, 0);
  assert.equal(f.attempts.length, 1);
});

for (const state of ["processing", "succeeded", "CONFIRMED", "UNCERTAIN"]) {
  test(`deadline recovery preserves ${state} and blocks expiry`, async () => {
    const f = await fixture();
    await f.service.startOnboarding(f.owner, "owner@example.test");
    await f.start();
    await f.order.update({ paymentDueAt: Timestamp.fromMillis(f.now()) });
    if (["CONFIRMED", "UNCERTAIN"].includes(state)) await f.payment.update({ status: state });
    else f.getIntent().status = state;
    f.provider.cancelPayment = async () => { throw new Error("Stripe unavailable"); };
    if (state === "UNCERTAIN") await assert.rejects(f.service.getPaymentStatus(f.owner, f.orderId), /Stripe unavailable/);
    else assert.deepEqual(await f.service.getPaymentStatus(f.owner, f.orderId), { status: state === "CONFIRMED" ? state : "PENDING" });
    await assert.rejects(expireUnpaidOrder(db, f.owner, f.orderId, f.now), { code: "failed-precondition" });
    assert.equal((await f.order.get()).data().status, "ACCEPTED");
    assert.equal((await f.trip.get()).data().openOrderCount, 1);
  });
}

for (const outcome of ["found", "missing", "unavailable"]) {
  test(`deadline recovery without an intent ID handles a ${outcome} lookup without creating`, async () => {
    const f = await fixture();
    await f.service.startOnboarding(f.owner, "owner@example.test");
    await f.order.update({ paymentDueAt: Timestamp.fromMillis(f.now() + 1_800_000) });
    if (outcome === "found") f.dropNextResponse();
    else f.provider.createPayment = async () => { throw new Error("Stripe unavailable"); };
    await assert.rejects(f.start());
    assert.equal((await f.operation.get()).data().intentId, undefined);
    f.provider.createPayment = async () => assert.fail("Recovery created an intent after the deadline");
    f.provider.findPayment = async (_id, reservation) => {
      if (outcome === "unavailable") throw new Error("Lookup unavailable");
      return f.intents.get(reservation.operationId) ?? null;
    };
    f.advance(0.5);
    await assert.rejects(f.start(), { details: { reason: "PAYMENT_DEADLINE_PASSED" } });
    const refresh = () => f.service.getPaymentStatus(f.owner, f.orderId);
    if (outcome === "unavailable") await assert.rejects(refresh(), /Lookup unavailable/);
    else assert.deepEqual(await refresh(), { status: outcome === "found" ? "FAILED" : "PENDING" });
    if (outcome !== "found") {
      await assert.rejects(expireUnpaidOrder(db, f.owner, f.orderId, f.now), { code: "failed-precondition" });
      f.advance(23.5);
      if (outcome === "unavailable") {
        await assert.rejects(refresh(), /Lookup unavailable/);
        await assert.rejects(expireUnpaidOrder(db, f.owner, f.orderId, f.now), { code: "failed-precondition" });
        return;
      }
      assert.deepEqual(await refresh(), { status: "FAILED" });
    }
    await expireUnpaidOrder(db, f.owner, f.orderId, f.now);
    assert.equal((await f.trip.get()).data().openOrderCount, 0);
    assert.equal(f.intents.size, outcome === "found" ? 1 : 0);
  });
}

for (const denial of ["refund", "settlement", "outsider", "malformed deadline"]) {
  test(`expiry denies ${denial} without changing order, counters or events`, async () => {
    const f = await fixture();
    await f.order.update({ paymentDueAt: denial === "malformed deadline" ? "invalid" : Timestamp.fromMillis(f.now()) });
    await f.trip.update({ capacity: 2, acceptedOrderCount: 1 });
    if (["refund", "settlement"].includes(denial)) {
      await db.doc(`${denial === "refund" ? "refunds" : "orderSettlements"}/${f.orderId}`).set({ status: "PENDING" });
    }
    const refs = [f.order, f.trip, f.payment, f.operation, db.doc(`tripOrderCounterWrites/${f.tripId}`),
      db.doc(`orderEvents/${f.orderId}_ORDER_EXPIRED`), db.doc(`reliabilitySummaries/${f.owner}`)];
    const before = (await db.getAll(...refs)).map((doc) => doc.data());
    await assert.rejects(expireUnpaidOrder(db, denial === "outsider" ? f.outsider : f.owner, f.orderId, f.now),
      { code: denial === "outsider" ? "permission-denied" : denial === "malformed deadline" ? "data-loss" : "failed-precondition" });
    assert.deepEqual((await db.getAll(...refs)).map((doc) => doc.data()), before);
  });
}

test("expiry replay preserves a pending late-capture refund and never refunds twice", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "owner@example.test");
  await f.start();
  const captured = { ...f.getIntent(), status: "succeeded", amount_received: f.amount };
  await f.order.update({ paymentDueAt: Timestamp.fromMillis(f.now()) });
  await f.service.getPaymentStatus(f.owner, f.orderId);
  await expireUnpaidOrder(db, f.owner, f.orderId, f.now);
  f.provider.refundStatus = "pending";
  assert.equal(await f.service.reconcilePayment(captured, true), "FAILED");
  const late = db.doc(`stripeLateCaptureRefunds/${f.orderId}`);
  const pending = (await late.get()).data();
  assert.equal(pending.status, "PENDING");
  await expireUnpaidOrder(db, f.owner, f.orderId, f.now);
  assert.deepEqual((await late.get()).data(), pending);
  await f.service.reconcilePayment(captured, true);
  assert.equal(f.refunds.size, 1);
  assert.equal((await f.trip.get()).data().openOrderCount, 0);
  await f.order.update({ status: "ACCEPTED", expiredUnpaid: FieldValue.delete() });
  await f.trip.update({ openOrderCount: 1 });
  for (const status of ["PENDING", "UNCERTAIN", "FAILED", "CONFIRMED"]) {
    await late.update({ status });
    await assert.rejects(expireUnpaidOrder(db, f.owner, f.orderId, f.now), { code: "failed-precondition" });
    assert.equal((await f.trip.get()).data().openOrderCount, 1);
  }
});

test("declining the current offer closes the order and decrements the trip counter once", async () => {
  const f = await fixture();
  await f.order.update({ status: "PENDING", agreedTerms: FieldValue.delete() });
  const input = { orderId: f.orderId, operationId: randomUUID(), expectedRevision: 0, decision: "REJECT" };
  await negotiateOrder(db, f.owner, input, "respond");
  await negotiateOrder(db, f.owner, input, "respond");
  const order = (await f.order.get()).data();
  assert.equal(order.status, "REJECTED");
  assert.equal(order.paymentDueAt, undefined);
  assert.equal((await db.collection("trips").doc(order.tripId).get()).data().openOrderCount, 0);
});

test("ambiguous partial refunds block handoff and recover the original provider attempt", async () => {
  const f = await capturedRefundFixture();
  const key = createHash("sha256").update("apple").digest("hex");
  await f.order.collection("replacementProposals").doc(key).set({
    productId: "apple", unitPriceCents: 350, response: "DECLINED", proposedAt: Timestamp.now(),
  });
  f.dropRefundReply();
  f.provider.hideRefunds = true;
  const prepare = () => f.service.prepareHandoff(f.owner, f.orderId);
  assert.deepEqual(await prepare(), { status: "UNCERTAIN" });
  await assert.rejects(f.service.startRefund(f.owner, f.orderId), { code: "failed-precondition" });
  f.advance(24);
  const refresh = () => f.service.getRefundStatus(f.requester.localId, f.orderId);
  assert.deepEqual(await refresh(), { status: null });
  assert.equal((await db.doc("orderSettlements/" + f.orderId).get()).data().status, "UNCERTAIN");
  f.provider.hideRefunds = false;
  assert.deepEqual(await refresh(), { status: null });
  assert.equal((await db.doc("orderSettlements/" + f.orderId).get()).data().status, "CONFIRMED");
  assert.equal(f.refundAttempts.length, 1);
  assert.equal([...f.refunds.values()][0].amount, 1000);
});

test("the requester recovers a failed handoff refund without the owner retrying", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  await f.start();
  const uid = f.requester.localId;
  f.getIntent().status = "processing";
  assert.deepEqual(await f.service.cancelPayment(uid, f.orderId), { status: "PENDING" });
  Object.assign(f.getIntent(), { status: "succeeded", amount_received: f.amount });
  await f.service.reconcilePayment(f.getIntent(), true);
  const key = createHash("sha256").update("apple").digest("hex");
  await f.order.collection("replacementProposals").doc(key).set({
    productId: "apple", unitPriceCents: 350, response: "ACCEPTED", proposedAt: Timestamp.now(),
  });
  const refresh = () => f.service.getRefundStatus(uid, f.orderId);
  assert.deepEqual(await refresh(), { status: null });
  assert.equal(f.refunds.size, 0);

  f.provider.refundStatus = "failed";
  assert.deepEqual(await f.service.prepareHandoff(f.owner, f.orderId), { status: "FAILED" });
  await assert.rejects(f.service.getRefundStatus(f.outsider, f.orderId), { code: "permission-denied" });
  // A failed lookup never permits a replacement attempt.
  const getRefund = f.provider.getRefund;
  f.provider.getRefund = async () => { throw new Error("Provider unavailable"); };
  assert.deepEqual(await refresh(), { status: null });
  assert.equal(f.refundAttempts.length, 1);
  f.provider.getRefund = getRefund;

  f.provider.refundStatus = "succeeded";
  assert.deepEqual(await refresh(), { status: null });
  assert.deepEqual(await refresh(), { status: null });
  assert.equal(new Set(f.refundAttempts).size, 2);
  const settlement = (await db.doc("orderSettlements/" + f.orderId).get()).data();
  assert.equal(settlement.status, "CONFIRMED");
  assert.equal(settlement.refundedCents, 300);
  assert.equal((await db.doc("refunds/" + f.orderId).get()).exists, false);
  assert.equal((await f.order.get()).data().status, "ACCEPTED");
});

test("expiry callable enforces verified-email authorization and delegates an idempotent close", async () => {
  const { expireUnpaidOrder: callable } = require("../src/index");
  const f = await fixture();
  const request = { data: { orderId: f.orderId }, auth: { uid: f.owner,
    token: { email: "owner@outside.ch", email_verified: true } } };
  await assert.rejects(callable.run({ data: request.data }), { code: "unauthenticated" });
  await assert.rejects(callable.run({ ...request, auth: { ...request.auth,
    token: { email: "owner@outside.ch", email_verified: false } } }), { code: "permission-denied" });
  await assert.rejects(callable.run({ ...request, data: { orderId: f.orderId, amount: 1 } }), { code: "invalid-argument" });
  await f.order.update({ paymentDueAt: Timestamp.fromMillis(Date.now() - 1) });
  await callable.run(request);
  await callable.run(request);
  assert.equal((await f.order.get()).data().expiredUnpaid, true);
});

// AI assistance: OpenAI Codex. First authorized cancellation time is independent of Stripe delay.
test("cancellation request timestamp is committed before the provider call", async () => {
  const f = await capturedRefundFixture();
  const create = f.provider.createRefund.bind(f.provider);
  let first;
  f.provider.createRefund = async (...args) => {
    first = (await f.refundOperation.get()).data().cancellationRequestedAt;
    assert.ok(first instanceof Timestamp);
    return create(...args);
  };
  await f.service.startRefund(f.owner, f.orderId);
  assert.deepEqual((await f.refundOperation.get()).data().cancellationRequestedAt, first);
  assert.equal((await f.refund.get()).data().cancellationRequestedAt, undefined);
});

test("cancellation request timestamp survives retries and delayed webhook reconciliation", async () => {
  const f = await capturedRefundFixture();
  f.provider.refundStatus = "pending";
  await f.service.startRefund(f.owner, f.orderId);
  const first = (await f.refundOperation.get()).data().cancellationRequestedAt;
  assert.ok(first instanceof Timestamp);
  f.advance(24);
  await f.service.startRefund(f.owner, f.orderId);
  await f.service.getRefundStatus(f.owner, f.orderId);
  const refund = structuredClone([...f.refunds.values()][0]);
  assert.equal(await f.service.reconcileRefund({ ...refund, status: "succeeded" }), "CONFIRMED");
  await f.service.startRefund(f.owner, f.orderId);
  assert.deepEqual((await f.refundOperation.get()).data().cancellationRequestedAt, first);
});

test("cancellation request timestamp survives a definitive-failure replacement attempt", async () => {
  const f = await capturedRefundFixture();
  f.provider.refundStatus = "failed";
  await f.service.startRefund(f.owner, f.orderId);
  const first = (await f.refundOperation.get()).data();
  assert.ok(first.cancellationRequestedAt instanceof Timestamp);
  f.provider.refundStatus = "succeeded";
  await f.service.startRefund(f.owner, f.orderId);
  const replacement = (await f.refundOperation.get()).data();
  assert.notEqual(replacement.operationId, first.operationId);
  assert.deepEqual(replacement.cancellationRequestedAt, first.cancellationRequestedAt);
});

test("cancellation request timestamp is not written for an unauthorized caller", async () => {
  const f = await capturedRefundFixture();
  await assert.rejects(f.service.startRefund(f.requester.localId, f.orderId), { code: "failed-precondition" });
  assert.equal((await f.refundOperation.get()).exists, false);
  assert.equal(f.refundAttempts.length, 0);
});

test("cancellation request timestamp is not invented for a legacy replacement", async () => {
  const f = await capturedRefundFixture();
  f.provider.refundStatus = "failed";
  await f.service.startRefund(f.owner, f.orderId);
  await f.refundOperation.update({ cancellationRequestedAt: FieldValue.delete() });
  f.provider.refundStatus = "succeeded";
  await f.service.startRefund(f.owner, f.orderId);
  assert.equal((await f.refundOperation.get()).data().cancellationRequestedAt, undefined);
});

test("cancellation request timestamp corruption fails closed before provider access", async () => {
  const f = await capturedRefundFixture();
  f.provider.refundStatus = "failed";
  await f.service.startRefund(f.owner, f.orderId);
  await f.refundOperation.update({ cancellationRequestedAt: "invalid" });
  const count = f.refundAttempts.length;
  await assert.rejects(f.service.startRefund(f.owner, f.orderId), { code: "data-loss" });
  assert.equal(f.refundAttempts.length, count);
});


test("concurrent cancellation request timestamps share the first committed value", async () => {
  const f = await capturedRefundFixture();
  const create = f.provider.createRefund.bind(f.provider);
  const observed = [];
  f.provider.createRefund = async (...args) => {
    observed.push((await f.refundOperation.get()).data().cancellationRequestedAt);
    return create(...args);
  };
  await Promise.all([f.service.startRefund(f.owner, f.orderId), f.service.startRefund(f.owner, f.orderId)]);
  const first = (await f.refundOperation.get()).data().cancellationRequestedAt;
  assert.ok(first instanceof Timestamp);
  assert.ok(observed.length > 0);
  for (const value of observed) assert.deepEqual(value, first);
  assert.equal(new Set(f.refundAttempts).size, 1);
});


test("reading cancellation status never reserves a cancellation request timestamp", async () => {
  const f = await capturedRefundFixture();
  for (const uid of [f.owner, f.requester.localId]) {
    assert.deepEqual(await f.service.getRefundStatus(uid, f.orderId), { status: null });
    assert.equal((await f.refundOperation.get()).exists, false);
    assert.equal((await f.refund.get()).exists, false);
  }
  assert.equal(f.refundAttempts.length, 0);
});

test("abandoning a lost Stripe creation reply recovers and cancels that same intent", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  f.dropNextResponse();
  await assert.rejects(f.start(), /Connection closed/);
  assert.equal((await f.operation.get()).data().intentId, undefined);
  assert.deepEqual(await f.service.cancelPayment(f.requester.localId, f.orderId), { status: "FAILED" });
  assert.equal(f.getIntent().status, "canceled");
  assert.equal(f.intents.size, 1);
  assert.equal(new Set(f.attempts).size, 1);
});

test("an expired attempt is reconciled by lookup and cancelled without replaying creation", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  f.dropNextResponse();
  await assert.rejects(f.start(), /Connection closed/);
  f.advance(24);
  f.provider.findPayment = async (id, reservation) => {
    assert.equal(id, f.orderId);
    return f.intents.get(reservation.operationId);
  };
  assert.deepEqual(await f.service.getPaymentStatus(f.owner, f.orderId), { status: "FAILED" });
  assert.equal(f.getIntent().status, "canceled");
  assert.equal(f.attempts.length, 1);
});

test("a missing expired intent releases the order for a new payment after the grace period", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  const create = f.provider.createPayment;
  f.provider.createPayment = async () => { throw new Error("Stripe rejected creation"); };
  f.provider.findPayment = async () => null;
  await assert.rejects(f.start(), /Stripe rejected creation/);
  const expired = (await f.operation.get()).data();

  f.advance(23);
  const cancel = () => f.service.cancelPayment(f.requester.localId, f.orderId);
  assert.deepEqual(await cancel(), { status: "PENDING" });
  f.advance(1);
  assert.deepEqual(await cancel(), { status: "FAILED" });
  assert.equal(f.intents.size, 0);

  f.provider.createPayment = create;
  assert.equal((await f.start()).status, "PENDING");
  assert.notEqual((await f.operation.get()).data().operationId, expired.operationId);
  assert.equal(f.intents.size, 1);
});

test("a verified success after cancellation refunds the capture once despite duplicate events", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  await f.start();
  await f.order.update({ status: "CANCELLED" });
  const intent = { ...f.getIntent(), status: "succeeded", amount_received: f.amount };
  assert.equal(await f.service.reconcilePayment(intent), "PENDING");
  assert.equal(f.refunds.size, 0);
  f.dropRefundReply();
  const duplicate = () => f.service.reconcilePayment(intent, true);
  assert.deepEqual(await Promise.all([duplicate(), duplicate()]), ["FAILED", "FAILED"]);
  await duplicate();
  assert.equal(f.refunds.size, 1);
  assert.equal([...f.refunds.values()][0].amount, f.amount);
  assert.equal((await db.doc("stripeLateCaptureRefunds/" + f.orderId).get()).data().status, "CONFIRMED");
});

async function payoutFixture() {
  // Isolate fake-provider writes from the real default-database Functions emulator triggers.
  const payoutDb = getFirestore(app, "payout-tests");
  const f = await capturedRefundFixture(payoutDb);
  const product = createHash("sha256").update("apple").digest("hex");
  await f.order.collection("replacementProposals").doc(product).set({
    productId: "apple", unitPriceCents: 350, response: "ACCEPTED", proposedAt: Timestamp.now(),
  });
  await f.service.prepareHandoff(f.owner, f.orderId);
  const intent = f.getIntent();
  intent.latest_charge = "ch_fixture";
  const transfers = new Map();
  const keys = [];
  const charge = {
    id: intent.latest_charge, payment_intent: intent.id, livemode: false, captured: true,
    currency: "chf", amount_captured: f.amount, amount_refunded: 300,
  };
  let loseReply = false;
  Object.assign(f.provider, {
    getCharge: async () => charge,
    findTransfer: async (_id, operation) => transfers.get(operation.operationId) ?? null,
    async createTransfer(id, operation) {
      keys.push(operation.operationId);
      if (!transfers.has(operation.operationId)) transfers.set(operation.operationId, {
        id: "tr_" + operation.operationId, livemode: false, currency: "chf", amount: operation.amountCents,
        destination: operation.accountId, source_transaction: operation.chargeId, amount_reversed: 0,
        reversed: false, transfer_group: "commando-" + operation.paymentOperationId,
        metadata: { commandoOrderId: id, commandoOperationId: operation.operationId },
      });
      if (loseReply) {
        loseReply = false;
        throw new Error("Lost transfer reply");
      }
      return transfers.get(operation.operationId);
    },
  });
  const payouts = createOrderPayout({ db: payoutDb, getProvider: () => f.provider, now: f.now });
  return { ...f, transfers, keys, charge, loseTransferReply() { loseReply = true; },
    send: () => payouts.send(f.orderId), record: payoutDb.doc("orderPayouts/" + f.orderId),
    settlement: payoutDb.doc("orderSettlements/" + f.orderId),
    problem: payoutDb.doc("orderProblems/" + f.orderId), event: payoutDb.doc("orderEvents/" + f.orderId + "_PAYOUT_SENT") };
}

test("concurrent delivery processing transfers only the final amount and publishes one event", async () => {
  const f = await payoutFixture();
  await f.order.update({ status: "DELIVERED" });
  await Promise.all([f.send(), f.send()]);
  await f.send();
  assert.equal(f.transfers.size, 1);
  assert.equal(new Set(f.keys).size, 1);
  assert.equal([...f.transfers.values()][0].amount, 975);
  const record = (await f.record.get()).data();
  assert.equal(record.status, "SENT");
  assert.equal(record.commandoId, f.owner);
  assert.equal(record.amountCents, 975);
  const event = (await f.event.get()).data();
  assert.equal(event.orderId, f.orderId);
  assert.equal(event.recipientId, f.owner);
  assert.equal(event.type, "PAYOUT_SENT");
});

test("a lost transfer response is reconciled by lookup without another transfer request", async () => {
  const f = await payoutFixture();
  await f.order.update({ status: "DELIVERED" });
  f.loseTransferReply();
  await assert.rejects(f.send(), /Lost transfer reply/);
  assert.equal((await f.record.get()).data().status, "PENDING");
  assert.equal((await f.event.get()).exists, false);
  f.advance(24);
  await f.send();
  assert.equal(f.keys.length, 1);
  assert.equal((await f.record.get()).data().status, "SENT");
});

test("payout waits for delivery, resolution of an open problem, and the expected Stripe refund", async () => {
  const f = await payoutFixture();
  await f.send();
  assert.equal((await f.record.get()).exists, false);
  await f.order.update({ status: "DELIVERED" });
  await f.problem.set({ status: "OPEN" });
  await assert.rejects(f.send(), { code: "failed-precondition", message: /Resolve the order problem/ });
  assert.equal((await f.record.get()).exists, false);

  const settlement = f.settlement;
  await f.problem.update({ status: "RESOLVED" });
  await settlement.update({ status: "UNCERTAIN" });
  await f.send();
  assert.equal((await f.record.get()).exists, false);
  await settlement.update({ status: "CONFIRMED" });
  f.charge.amount_refunded = 0;
  await assert.rejects(f.send(), { code: "failed-precondition", message: /settled amount/ });
  assert.equal(f.keys.length, 0);
  f.advance(24);
  f.charge.amount_refunded = 300;
  await f.send();
  assert.equal(f.keys.length, 1);
});

test("Firestore earnings are beneficiary-only and payout data cannot be written by an Android client", async () => {
  const f = await fixture();
  const owner = await signIn();
  await db.doc("orderPayouts/" + f.orderId).set({
    orderId: f.orderId, amountCents: f.amount, commandoId: owner.localId, status: "SENT",
  });
  const path = "orderPayouts/" + f.orderId;
  assert.equal((await clientRead(path, owner.idToken)).status, 200);
  assert.equal((await clientRead(path, f.requester.idToken)).status, 403);
  const base = "http://" + process.env.FIRESTORE_EMULATOR_HOST +
    "/v1/projects/" + project + "/databases/(default)/documents";
  const headers = { Authorization: "Bearer " + owner.idToken, "Content-Type": "application/json" };
  const query = await fetch(base + ":runQuery", { method: "POST", headers, body: JSON.stringify({
    structuredQuery: { from: [{ collectionId: "orderPayouts" }], where: { fieldFilter: {
      field: { fieldPath: "commandoId" }, op: "EQUAL", value: { stringValue: owner.localId },
    } } },
  }) });
  assert.equal(query.status, 200);
  const matches = await query.json();
  assert.equal(matches.filter((result) => result.document).length, 1);
  assert.equal((await fetch(base + "/" + path, { method: "DELETE", headers })).status, 403);
  await db.doc("stripeOrderPayouts/" + f.orderId).set({ accountId: "acct_fixture" });
  assert.equal((await clientRead("stripeOrderPayouts/" + f.orderId, owner.idToken)).status, 403);
});

test("a lost cancellation response is reconciled from the now-cancelled Stripe intent", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  await f.start();
  const cancel = f.provider.cancelPayment;
  f.provider.cancelPayment = async (id) => {
    await cancel(id);
    throw new Error("Lost cancel reply");
  };
  assert.deepEqual(await f.service.cancelPayment(f.requester.localId, f.orderId), { status: "FAILED" });
  assert.equal((await f.payment.get()).data().status, "FAILED");
  assert.equal(f.intents.size, 1);
});

test("replayed success after a normal paid cancellation does not create a second refund", async () => {
  const f = await capturedRefundFixture();
  await f.service.startRefund(f.owner, f.orderId);
  await f.order.update({ status: "CANCELLED" });
  assert.equal(await f.service.reconcilePayment(f.getIntent(), true), "CONFIRMED");
  assert.equal(f.refunds.size, 1);
  assert.equal((await db.doc("stripeLateCaptureRefunds/" + f.orderId).get()).exists, false);
});

// AI assistance: OpenAI Codex (#571).
test("a late capture waits for Stripe recovery and never creates again past the retry window", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  await f.start();
  await f.order.update({ status: "CANCELLED" });
  const intent = { ...f.getIntent(), status: "succeeded", amount_received: f.amount };
  const reconcile = () => f.service.reconcilePayment(intent, true);
  const record = db.doc("stripeLateCaptureRefunds/" + f.orderId);

  f.provider.cacheRefundError = true;
  f.provider.hideRefunds = true;
  f.provider.refundStatus = "pending";
  await assert.rejects(reconcile(), { code: "unavailable" });
  assert.equal((await record.get()).data().status, "PENDING");
  f.advance(24);
  await assert.rejects(reconcile(), { code: "unavailable" });
  assert.equal(f.refundAttempts.length, 1);

  f.provider.hideRefunds = false;
  assert.equal(await reconcile(), "FAILED");
  const refund = [...f.refunds.values()][0];
  assert.equal((await record.get()).data().refundId, refund.id);
  assert.equal(await f.service.reconcileLateRefund({ ...refund, amount: f.amount - 1 }), null);
  assert.equal(await f.service.reconcileLateRefund({ ...refund, livemode: undefined }), null);
  assert.equal(await f.service.reconcileLateRefund({ ...refund, status: "failed" }), "FAILED");
  assert.equal(await f.service.reconcileLateRefund(refund), "FAILED");

  refund.status = "succeeded";
  assert.equal(await reconcile(), "FAILED");
  assert.equal((await record.get()).data().status, "CONFIRMED");
  assert.equal(f.refundAttempts.length, 1);
});

test("abandonment propagates a failed cancellation when the provider state never changed", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  await f.start();
  f.provider.cancelPayment = async () => { throw new Error("Stripe cancellation failed"); };
  await assert.rejects(f.service.cancelPayment(f.requester.localId, f.orderId), /Stripe cancellation failed/);
  assert.equal((await f.payment.get()).data().status, "PENDING");
  assert.equal((await f.operation.get()).data().abandoned, true);
  assert.equal(f.attempts.length, 1);
});

test("legacy attempt recovery can look up its intent without calling Stripe create again", async () => {
  const f = await fixture();
  await f.service.startOnboarding(f.owner, "commando@example.test");
  await f.start();
  await f.operation.update({ termsRevision: FieldValue.delete(), intentId: FieldValue.delete() });
  f.provider.findPayment = async (_id, reservation) => f.intents.get(reservation.operationId);
  assert.deepEqual(await f.service.cancelPayment(f.requester.localId, f.orderId), { status: "FAILED" });
  assert.equal(f.getIntent().status, "canceled");
  assert.equal(f.attempts.length, 1);
});
