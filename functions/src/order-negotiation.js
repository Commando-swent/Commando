// AI assistance: OpenAI Codex. Trusted versioned negotiation for Stripe checkout.
const { FieldValue, Timestamp } = require("firebase-admin/firestore");
const { requireCondition, validDocumentId } = require("./payment-contract");

const maxInt = 2_147_483_647;
const maxHandoffLocationLength = 1000;
const maxTimestampMillis = 253402300799999;
const paymentDeadlineDurationMs = 30 * 60_000;

function isNonNegativeInt(value) {
  return Number.isInteger(value) && value >= 0 && value <= maxInt;
}

function validParticipants(requesterId, ownerId) {
  return validDocumentId(requesterId) && validDocumentId(ownerId) && requesterId !== ownerId;
}

function validProposer(proposerId, revision, requesterId, ownerId) {
  return proposerId === requesterId || (revision > 0 && proposerId === ownerId);
}

function validTerms(terms) {
  return isNonNegativeInt(terms.feeCents) && typeof terms.location === "string" &&
    terms.location.trim().length > 0 && terms.location.length <= maxHandoffLocationLength &&
    terms.at instanceof Timestamp && terms.at.toMillis() > 0;
}

function acceptedTotal(order, fee) {
  requireCondition(Array.isArray(order.items) && order.items.length >= 1 && order.items.length <= 5 &&
    isNonNegativeInt(fee), "failed-precondition", "Invalid order terms.");
  const ids = new Set();
  const total = order.items.reduce((sum, item) => {
    requireCondition(item && typeof item.productId === "string" && !ids.has(item.productId) &&
      Number.isSafeInteger(item.unitPriceCents) && item.unitPriceCents >= 0 &&
      Number.isSafeInteger(item.quantity) && item.quantity > 0,
    "failed-precondition", "Invalid order items.");
    ids.add(item.productId);
    return sum + item.unitPriceCents * item.quantity;
  }, fee);
  requireCondition(Number.isSafeInteger(total) && total <= maxInt,
    "failed-precondition", "Invalid order total.");
  return total;
}

function frozenAgreement(order, ownerId) {
  const terms = order.agreedTerms;
  const { requesterId, revision = 0 } = order;
  requireCondition(terms && Object.keys(terms).length === 7 && isNonNegativeInt(revision) &&
    terms.revision === revision && validParticipants(requesterId, ownerId) &&
    validProposer(terms.proposerId, revision, requesterId, ownerId) &&
    terms.acceptedBy === (terms.proposerId === requesterId ? ownerId : requesterId) &&
    validTerms(terms) && terms.feeCents === order.commissionCents &&
    terms.totalCents === acceptedTotal(order, terms.feeCents),
  "failed-precondition", "Both participants must accept the same order terms.");
  return terms;
}

function currentOffer(order, trip, revision, persisted) {
  if (persisted !== undefined) {
    requireCondition(persisted && Object.keys(persisted).length === 6 &&
      isNonNegativeInt(persisted.revision) && persisted.revision <= revision &&
      persisted.status === "OPEN" && validTerms(persisted) &&
      validProposer(persisted.proposerId, persisted.revision, order.requesterId, trip.ownerId),
    "failed-precondition", "Invalid persisted offer.");
    if (persisted.revision === revision) return persisted;
  }
  // A pending requester edit advances the order revision without rewriting the old offer.
  const offer = {
    revision, proposerId: order.requesterId, feeCents: order.commissionCents,
    location: trip.handoffLocation?.name, at: trip.returnAt ?? trip.scheduledAt, status: "OPEN",
  };
  requireCondition(validTerms(offer), "failed-precondition", "Invalid initial order terms.");
  return offer;
}

// Use the current order, not the last counteroffer. A legacy low offer can still be replaced or declined.
function requireMinimumFee(order, feeCents, code) {
  requireCondition(isNonNegativeInt(order.commissionCents),
    "failed-precondition", "Invalid order commission.");
  requireCondition(feeCents >= order.commissionCents, code, "Delivery fee is below the order commission.");
}

function reserveTripCapacity(tx, tripRef, trip) {
  if (trip.capacity === undefined) return;
  requireCondition(Number.isSafeInteger(trip.capacity) && trip.capacity > 0 &&
    Number.isSafeInteger(trip.acceptedOrderCount) && trip.acceptedOrderCount >= 0,
  "failed-precondition", "Invalid trip capacity.");
  requireCondition(trip.acceptedOrderCount < trip.capacity,
    "resource-exhausted", "Trip is full.");
  tx.update(tripRef, { acceptedOrderCount: FieldValue.increment(1) });
}

function acceptedOrderUpdate(order, trip, offer, revision, uid) {
  const acceptedAtMs = Date.now();
  requireCondition(order.paymentDueAt === undefined, "failed-precondition", "The payment deadline is already set.");
  requireCondition(offer.at.toMillis() > acceptedAtMs, "aborted", "The offer handoff has expired.");
  // A trip moved after the offer must not freeze a handoff that now precedes the trip.
  requireCondition(trip.scheduledAt instanceof Timestamp &&
    offer.at.toMillis() >= trip.scheduledAt.toMillis(), "aborted", "The offer handoff has expired.");
  const agreement = { revision, proposerId: offer.proposerId, acceptedBy: uid,
    feeCents: offer.feeCents, location: offer.location, at: offer.at,
    totalCents: acceptedTotal(order, offer.feeCents) };
  return { status: "ACCEPTED", commissionCents: offer.feeCents,
    agreedTerms: agreement, paymentProvider: "stripe",
    paymentDueAt: Timestamp.fromMillis(acceptedAtMs + paymentDeadlineDurationMs) };
}

async function negotiateOrder(db, uid, input, action) {
  const { orderId, operationId, expectedRevision, terms, decision } = input ?? {};
  requireCondition(validDocumentId(orderId) && validDocumentId(operationId) &&
    isNonNegativeInt(expectedRevision) && (action !== "propose" || expectedRevision < maxInt),
  "invalid-argument", "Invalid negotiation request.");
  let proposedTerms;
  if (action === "propose") {
    requireCondition(Number.isSafeInteger(terms?.atMillis) &&
      terms.atMillis > 0 && terms.atMillis <= maxTimestampMillis,
    "invalid-argument", "Invalid proposed terms.");
    proposedTerms = { feeCents: terms.feeCents, location: terms.location,
      at: Timestamp.fromMillis(terms.atMillis) };
    requireCondition(validTerms(proposedTerms), "invalid-argument", "Invalid proposed terms.");
  } else {
    requireCondition(["ACCEPT", "REJECT"].includes(decision), "invalid-argument", "Invalid decision.");
  }
  const signature = JSON.stringify([uid, action, expectedRevision,
    action === "propose" ? [terms.feeCents, terms.location, terms.atMillis] : decision]);
  const orderRef = db.collection("orders").doc(orderId);
  const offerRef = db.collection("orderOffers").doc(orderId);
  const receipt = offerRef.collection("operations").doc(operationId);
  return db.runTransaction(async (tx) => {
    const order = (await tx.get(orderRef)).data();
    requireCondition(order && validDocumentId(order.tripId), "not-found", "Order not found.");
    const [tripDoc, offerDoc, previous, payment, refund] = await tx.getAll(
      db.collection("trips").doc(order.tripId), offerRef, receipt,
      db.collection("payments").doc(orderId), db.collection("refunds").doc(orderId));
    const trip = tripDoc.data();
    requireCondition(trip && validParticipants(order.requesterId, trip.ownerId) &&
      [order.requesterId, trip.ownerId].includes(uid), "permission-denied", "Only participants can negotiate.");
    if (previous.exists) {
      requireCondition(previous.data().signature === signature, "invalid-argument", "Operation ID was reused.");
      return {};
    }
    const { revision = 0 } = order;
    requireCondition(isNonNegativeInt(revision), "failed-precondition", "Invalid order revision.");
    requireCondition(order.status === "PENDING" && trip.status === "PUBLISHED" &&
      !payment.exists && !refund.exists && revision === expectedRevision,
    "aborted", "This offer is no longer current.");
    requireCondition(order.agreedTerms === undefined, "failed-precondition", "Invalid pending order terms.");
    const offer = currentOffer(order, trip, revision, offerDoc.data());
    requireCondition(uid !== offer.proposerId, "permission-denied", "Wait for the other participant.");
    if (action === "propose") {
      requireCondition(trip.scheduledAt instanceof Timestamp, "failed-precondition", "Invalid trip schedule.");
      requireCondition(terms.atMillis > Date.now() && terms.atMillis >= trip.scheduledAt.toMillis(),
        "invalid-argument", "Handoff is before the trip.");
      requireMinimumFee(order, proposedTerms.feeCents, "invalid-argument");
      acceptedTotal(order, proposedTerms.feeCents);
      tx.update(orderRef, { revision: revision + 1 });
      tx.set(offerRef, { revision: revision + 1, proposerId: uid, ...proposedTerms, status: "OPEN" });
    } else {
      const accepted = decision === "ACCEPT";
      const type = accepted ? "ORDER_ACCEPTED" : "ORDER_REJECTED";
      if (accepted) {
        requireMinimumFee(order, offer.feeCents, "failed-precondition");
        reserveTripCapacity(tx, tripDoc.ref, trip);
        tx.update(orderRef, acceptedOrderUpdate(order, trip, offer, revision, uid));
      } else {
        requireCondition(Number.isSafeInteger(trip.openOrderCount) && trip.openOrderCount > 0,
          "failed-precondition", "Invalid open-order count.");
        tx.update(orderRef, { status: "REJECTED" });
        tx.update(tripDoc.ref, { openOrderCount: FieldValue.increment(-1) });
      }
      tx.set(offerRef, { ...offer, status: accepted ? "AGREED" : "DECLINED" });
      tx.create(db.collection("orderEvents").doc(orderId + "_" + type), {
        orderId, type, recipientId: offer.proposerId, occurredAt: FieldValue.serverTimestamp(),
      });
    }
    tx.create(receipt, { signature });
    return {};
  });
}

module.exports = { acceptedTotal, frozenAgreement, negotiateOrder };
