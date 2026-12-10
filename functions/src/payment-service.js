// AI assistance: OpenAI Codex. Provider payment orchestration for issue #484.
const { currency, creationRetryWindowMs, requireCondition, validDocumentId, newReservation, requireSafeCreationRetry } = require("./payment-contract");
const { frozenAgreement } = require("./order-negotiation");
const { paymentDeadlineReached } = require("./order-expiry");
const { createHandoffSettlement } = require("./handoff-settlement");
const { createRefundService } = require("./refund-service");
const { createLateCaptureRefund } = require("./late-capture-refund");

// Leave an hour for an in-flight create to settle after we stop issuing replays at 23h.
const missingIntentGraceMs = 60 * 60 * 1000;

const methods = {
  CARD: { stripeType: "card", minimum: 50, maximum: 99_999_999 },
  TWINT: { stripeType: "twint", minimum: 50, maximum: 500_000 },
};

function matchesPaymentIntent(intent, reservation, payment, orderId, order) {
  return reservation && payment?.provider === "stripe" &&
    intent.metadata.commandoOperationId === reservation.operationId &&
    intent.metadata.commandoAccountId === reservation.accountId &&
    (!reservation.intentId || reservation.intentId === intent.id) &&
    intent.amount === reservation.amountCents && payment.amountCents === reservation.amountCents &&
    payment.method === reservation.method &&
    intent.payment_method_types.length === 1 &&
    intent.payment_method_types[0] === methods[reservation.method]?.stripeType &&
    payment.orderId === orderId && payment.requesterId === order.data()?.requesterId;
}

/** Coordinates Firebase transactions with Stripe calls outside retryable transaction callbacks. */
function createPaymentService({ db, provider, now = Date.now }) {
  const { prepareHandoff, recoverHandoff, reconcileHandoffRefund } = createHandoffSettlement({ db, provider, now });
  const orderRef = (id) => db.collection("orders").doc(id);
  const tripRef = (id) => db.collection("trips").doc(id);
  const publicPaymentRef = (id) => db.collection("payments").doc(id);
  const privatePaymentRef = (id) => db.collection("stripePayments").doc(id);
  const lateCapture = createLateCaptureRefund({ db, provider, now });
  const beneficiaryRef = (uid) => db.collection("stripeBeneficiaries").doc(uid);

  function requireDeadlineOpen(deadline) {
    requireCondition(!paymentDeadlineReached(deadline, now()), "failed-precondition",
      "The payment deadline has passed. Refresh payment status.", { reason: "PAYMENT_DEADLINE_PASSED" });
  }

  async function startOnboarding(uid, contactEmail) {
    const ref = beneficiaryRef(uid);
    const reservation = await db.runTransaction(async (tx) => {
      const existing = (await tx.get(ref)).data();
      if (existing?.accountId || existing?.contactEmail) return existing;
      requireCondition(typeof contactEmail === "string" && contactEmail.includes("@"),
        "failed-precondition", "Add an email address to your account before starting onboarding.");
      const reservation = { ...(existing ?? newReservation(now)), contactEmail };
      if (existing) tx.update(ref, { contactEmail });
      else tx.create(ref, reservation);
      return reservation;
    });
    let accountId = reservation.accountId;
    if (!accountId) {
      requireSafeCreationRetry(reservation, now);
      accountId = await provider.createBeneficiary(reservation.operationId, reservation.contactEmail);
      await db.runTransaction(async (tx) => {
        const current = (await tx.get(ref)).data();
        requireCondition(current?.operationId === reservation.operationId &&
          (!current.accountId || current.accountId === accountId),
          "internal", "The beneficiary operation could not be reconciled.");
        tx.update(ref, { accountId, contactEmail: null });
      });
    }
    const status = await provider.getBeneficiary(accountId);
    return {
      started: true,
      ...status,
      onboardingUrl: (!status.detailsSubmitted || status.informationRequired)
        ? await provider.createOnboardingLink(accountId)
        : null,
    };
  }

  async function getOnboardingStatus(uid) {
    const record = (await beneficiaryRef(uid).get()).data();
    if (!record?.accountId) {
      return { started: Boolean(record), detailsSubmitted: false, informationRequired: false, transfersEnabled: false, payoutsEnabled: false };
    }
    return { started: true, ...await provider.getBeneficiary(record.accountId) };
  }

  async function reservePayment(uid, orderId, method, verifiedAccountId, paymentConfiguration) {
    return db.runTransaction(async (tx) => {
      const order = (await tx.get(orderRef(orderId))).data();
      requireCondition(order, "not-found", "Order not found.");
      requireCondition(order.requesterId === uid, "permission-denied", "Only the requester can pay.");
      const [previous, publicSnapshot] = await tx.getAll(privatePaymentRef(orderId), publicPaymentRef(orderId));
      const payment = publicSnapshot.data();
      if (payment?.provider === "stripe" && payment.status === "CONFIRMED" && previous.exists) {
        return { terminalStatus: payment.status };
      }
      requireDeadlineOpen(order.paymentDueAt);
      const retryCanceled = previous.exists && payment?.provider === "stripe" && payment.status === "FAILED";
      if (previous.exists && !retryCanceled) {
        const reservation = previous.data();
        requireCondition(payment?.provider === "stripe", "internal", "Payment state is inconsistent.");
        requireCondition(payment.method === method, "failed-precondition",
          "This order already has a payment using a different method.");
        requireCondition(order.status === "ACCEPTED", "failed-precondition", "The order is no longer payable.");
        requireCondition(!reservation.abandoned, "failed-precondition",
          "This attempt is being cancelled. Refresh its status.");
        requireCondition(reservation.termsRevision !== undefined, "failed-precondition",
          "This older payment needs recovery. Refresh its status or contact support.");
        requireCondition(validDocumentId(order.tripId), "failed-precondition", "The order has no eligible Commando.");
        const trip = (await tx.get(tripRef(order.tripId))).data();
        const agreement = frozenAgreement(order, trip?.ownerId);
        requireCondition(reservation.termsRevision === agreement.revision &&
          reservation.amountCents === agreement.totalCents && payment.amountCents === agreement.totalCents &&
          payment.orderId === orderId && payment.requesterId === uid && reservation.method === payment.method,
        "failed-precondition", "The agreement no longer matches this payment.");
        return { ...reservation, paymentDueAt: order.paymentDueAt };
      }

      requireCondition(order.status === "ACCEPTED" && validDocumentId(order.tripId),
        "failed-precondition", "The order must be accepted before payment.");
      requireCondition(retryCanceled || !payment || (payment.status === "FAILED" && !payment.provider),
        "failed-precondition", "The order already has a payment.");

      const trip = (await tx.get(tripRef(order.tripId))).data();
      requireCondition(validDocumentId(trip?.ownerId) && trip.ownerId !== uid,
        "failed-precondition", "The order has no eligible Commando.");
      const [beneficiary, refund] = await tx.getAll(beneficiaryRef(trip.ownerId), db.collection("refunds").doc(orderId));
      requireCondition(!refund.exists, "failed-precondition", "The order already has a refund.");
      const accountId = beneficiary.data()?.accountId;
      requireCondition(accountId, "failed-precondition", "The Commando must start payout onboarding.", { reason: "PAYOUT_SETUP_REQUIRED" });

      const agreement = frozenAgreement(order, trip.ownerId);
      const amountCents = agreement.totalCents;
      requireCondition(amountCents >= methods[method].minimum && amountCents <= methods[method].maximum,
        "failed-precondition", "The accepted total is outside the limits of this payment method.", { reason: "PAYMENT_METHOD_LIMIT" });
      if (!verifiedAccountId) return { accountToVerify: accountId };
      requireCondition(verifiedAccountId === accountId, "aborted", "The beneficiary changed. Try again.");
      requireDeadlineOpen(order.paymentDueAt);
      const reservation = { ...newReservation(now), accountId, amountCents, method, termsRevision: agreement.revision };
      if (paymentConfiguration) reservation.paymentConfiguration = paymentConfiguration;
      tx.set(privatePaymentRef(orderId), reservation);
      tx.set(publicPaymentRef(orderId), {
        orderId, requesterId: uid, amountCents, method, provider: "stripe", status: "PENDING",
      });
      return { ...reservation, paymentDueAt: order.paymentDueAt };
    });
  }

  async function startPayment(uid, orderId, method) {
    requireCondition(validDocumentId(orderId) && typeof method === "string" && Object.hasOwn(methods, method),
      "invalid-argument", "A valid orderId and payment method (CARD or TWINT) are required.");
    let reservation = await reservePayment(uid, orderId, method);
    if (reservation.accountToVerify) {
      const beneficiary = await provider.getBeneficiary(reservation.accountToVerify);
      requireCondition(beneficiary.transfersEnabled && beneficiary.payoutsEnabled,
        "failed-precondition", "The Commando must complete payout onboarding.", { reason: "PAYOUT_SETUP_REQUIRED" });
      const configuration = provider.getPaymentConfiguration?.(methods[method].stripeType);
      reservation = await reservePayment(uid, orderId, method, reservation.accountToVerify, configuration);
    }
    if (reservation.terminalStatus) return { status: reservation.terminalStatus, clientSecret: null };

    if (!reservation.intentId) requireDeadlineOpen(reservation.paymentDueAt);
    const intent = await recoverIntent(orderId, reservation, true);
    requireCondition(intent, "failed-precondition", "Stripe has not resolved this payment. Refresh its status.");
    const matchesReservation = intent.metadata?.commandoOrderId === orderId &&
      intent.metadata?.commandoOperationId === reservation.operationId;
    const status = matchesReservation ? await reconcilePayment(intent) : null;
    requireCondition(status, "internal", "Stripe returned an unrecognized payment.");
    const actionable = ["requires_payment_method", "requires_confirmation", "requires_action"].includes(intent.status);
    if (status === "PENDING" && actionable) requireDeadlineOpen(reservation.paymentDueAt);
    return { status, clientSecret: status === "PENDING" && actionable && await canPresent(orderId, reservation) ? intent.client_secret : null };
  }

  async function canPresent(orderId, reservation) {
    const [order, operation] = await db.getAll(orderRef(orderId), privatePaymentRef(orderId));
    requireDeadlineOpen(order.data()?.paymentDueAt);
    return order.data()?.status === "ACCEPTED" && operation.data()?.operationId === reservation.operationId &&
      !operation.data()?.abandoned;
  }

  async function recoverIntent(orderId, reservation, mayCreate) {
    if (reservation.intentId) return provider.getPayment(reservation.intentId);
    if (mayCreate && !paymentDeadlineReached(reservation.paymentDueAt, now()) && reservation.termsRevision !== undefined &&
        now() - reservation.reservedAt < creationRetryWindowMs) {
      try {
        return await provider.createPayment(orderId, reservation, methods[reservation.method].stripeType);
      } catch (error) {
        const found = await provider.findPayment?.(orderId, reservation);
        if (found) return found;
        throw error;
      }
    }
    return await provider.findPayment?.(orderId, reservation) ?? null;
  }

  async function reconcilePayment(intent, verifiedEvent = false) {
    const orderId = intent.metadata?.commandoOrderId;
    if (!validDocumentId(orderId) || !validDocumentId(intent.id) ||
        intent.livemode !== false || intent.currency !== currency ||
        !Array.isArray(intent.payment_method_types)) return null;
    const result = await db.runTransaction(async (tx) => {
      const [privateSnapshot, publicSnapshot, order] =
        await tx.getAll(privatePaymentRef(orderId), publicPaymentRef(orderId), orderRef(orderId));
      const reservation = privateSnapshot.data();
      const payment = publicSnapshot.data();
      if (!matchesPaymentIntent(intent, reservation, payment, orderId, order)) return null;

      const succeeded = verifiedEvent && intent.status === "succeeded" &&
        intent.amount_received === reservation.amountCents;
      if (succeeded && order.data()?.status === "CANCELLED") {
        const refund = await lateCapture.reserve(tx, orderId, reservation, intent.id);
        if (!reservation.intentId) tx.update(privateSnapshot.ref, { intentId: intent.id });
        const pending = ["PENDING", "UNCERTAIN"].includes(payment.status);
        if (pending) tx.update(publicSnapshot.ref, { status: "FAILED" });
        return { status: pending ? "FAILED" : payment.status, refund };
      }
      if (payment.status === "CONFIRMED" || payment.status === "FAILED") return { status: payment.status };
      let status = "PENDING";
      if (succeeded) status = "CONFIRMED";
      if (intent.status === "canceled") status = "FAILED";
      if (!reservation.intentId) tx.update(privateSnapshot.ref, { intentId: intent.id });
      if (status !== payment.status) tx.update(publicSnapshot.ref, { status });
      return { status };
    });
    if (result?.refund) await lateCapture.resolve(orderId, result.refund);
    return result?.status ?? null;
  }

  async function getPaymentStatus(uid, orderId) {
    requireCondition(validDocumentId(orderId), "invalid-argument", "A valid orderId is required.");
    const order = (await orderRef(orderId).get()).data();
    requireCondition(order, "not-found", "Order not found.");
    const ownsTrip = order.requesterId !== uid && validDocumentId(order.tripId) &&
      (await tripRef(order.tripId).get()).data()?.ownerId === uid;
    requireCondition(order.requesterId === uid || ownsTrip, "permission-denied", "Only participants can read payment status.");

    const payment = (await publicPaymentRef(orderId).get()).data();
    if (payment?.provider !== "stripe") return { status: null };
    if (!["PENDING", "UNCERTAIN"].includes(payment.status)) return { status: payment.status };
    const operation = (await privatePaymentRef(orderId).get()).data();
    if (!operation) return { status: payment.status };
    if (operation.abandoned || paymentDeadlineReached(order.paymentDueAt, now()) ||
        now() - operation.reservedAt >= creationRetryWindowMs) {
      return abandonPayment(orderId, operation.operationId);
    }
    const intent = await recoverIntent(orderId, operation, false);
    if (!intent) return { status: payment.status };
    const status = intent.metadata?.commandoOrderId === orderId ? await reconcilePayment(intent) : null;
    requireCondition(status, "internal", "Stripe returned an unrecognized payment.");
    return { status };
  }

  async function abandonPayment(orderId, operationId) {
    const operation = await db.runTransaction(async (tx) => {
      const [order, stored, payment] = await tx.getAll(orderRef(orderId), privatePaymentRef(orderId), publicPaymentRef(orderId));
      const current = stored.data();
      if (current?.operationId !== operationId || !["PENDING", "UNCERTAIN"].includes(payment.data()?.status) ||
          order.data()?.status !== "ACCEPTED") return null;
      if (!current.abandoned) tx.update(stored.ref, { abandoned: true });
      return { ...current, paymentDueAt: order.data().paymentDueAt };
    });
    if (!operation) return { status: (await publicPaymentRef(orderId).get()).data()?.status ?? null };

    const mayRelease = operation.termsRevision !== undefined && !operation.intentId &&
      now() - operation.reservedAt >= creationRetryWindowMs + missingIntentGraceMs &&
      typeof provider.findPayment === "function";
    const intent = await recoverIntent(orderId, operation, true);
    if (!intent && mayRelease) {
      return db.runTransaction(async (tx) => {
        const [order, stored, publicPayment] =
          await tx.getAll(orderRef(orderId), privatePaymentRef(orderId), publicPaymentRef(orderId));
        const current = stored.data();
        const payment = publicPayment.data();
        if (current?.operationId === operationId && current.abandoned && !current.intentId &&
            order.data()?.status === "ACCEPTED" && payment?.provider === "stripe" &&
            ["PENDING", "UNCERTAIN"].includes(payment.status)) {
          tx.update(publicPayment.ref, { status: "FAILED" });
          return { status: "FAILED" };
        }
        return { status: payment?.status ?? null };
      });
    }
    if (!intent) return { status: (await publicPaymentRef(orderId).get()).data()?.status ?? null };
    const status = intent.metadata?.commandoOrderId === orderId &&
      intent.metadata?.commandoOperationId === operationId ? await reconcilePayment(intent) : null;
    requireCondition(status, "aborted", "The payment attempt changed. Refresh its status.");
    if (status !== "PENDING" || ["succeeded", "processing"].includes(intent.status)) return { status };
    try {
      const canceled = await provider.cancelPayment(intent.id, operationId);
      const result = await reconcilePayment(canceled);
      requireCondition(result, "aborted", "The payment attempt changed. Refresh its status.");
      return { status: result };
    } catch (error) {
      const updated = await provider.getPayment(intent.id);
      if (["processing", "succeeded", "canceled"].includes(updated.status)) {
        const result = await reconcilePayment(updated);
        requireCondition(result, "aborted", "The payment attempt changed. Refresh its status.");
        return { status: result };
      }
      throw error;
    }
  }

  async function cancelPayment(uid, orderId) {
    requireCondition(validDocumentId(orderId), "invalid-argument", "A valid orderId is required.");
    const [order, stored, payment] = await db.getAll(orderRef(orderId), privatePaymentRef(orderId), publicPaymentRef(orderId));
    requireCondition(order.exists, "not-found", "Order not found.");
    requireCondition(order.data().requesterId === uid, "permission-denied", "Only the requester can cancel an attempt.");
    const operation = stored.data();
    const paymentData = payment.data();
    requireCondition(operation && paymentData?.provider === "stripe" &&
      order.data().status === "ACCEPTED", "failed-precondition", "There is no cancellable payment.");
    if (["CONFIRMED", "FAILED"].includes(paymentData.status)) return { status: paymentData.status };
    if (operation.termsRevision === undefined && !operation.intentId) {
      const intent = await recoverIntent(orderId, operation, false);
      requireCondition(intent && await reconcilePayment(intent), "unavailable",
        "This older payment needs recovery before it can be cancelled. Contact support.");
    }
    return abandonPayment(orderId, operation.operationId);
  }

  async function getCheckoutMethods() {
    const enabled = await Promise.all(Object.entries(methods).map(async ([method, { stripeType }]) =>
      await provider.isPaymentMethodEnabled(stripeType) ? method : null));
    return enabled.filter(Boolean);
  }

  return { startOnboarding, getOnboardingStatus, startPayment, getPaymentStatus, reconcilePayment,
    getCheckoutMethods, cancelPayment, reconcileLateRefund: lateCapture.reconcile,
    ...createRefundService({ db, provider, now, recoverHandoff }), prepareHandoff, reconcileHandoffRefund };
}

module.exports = { createPaymentService, currency };
