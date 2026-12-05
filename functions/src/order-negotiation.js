// AI assistance: OpenAI Codex. Trusted versioned negotiation for Stripe checkout.
const { FieldValue, Timestamp } = require("firebase-admin/firestore");
const { requireCondition, validDocumentId } = require("./payment-contract");

function acceptedTotal(order, fee) {
  requireCondition(Array.isArray(order.items) && order.items.length >= 1 && order.items.length <= 5 &&
    Number.isSafeInteger(fee) && fee >= 0, "failed-precondition", "Invalid order terms.");
  const ids = new Set();
  const total = order.items.reduce((sum, item) => {
    requireCondition(item && typeof item.productId === "string" && !ids.has(item.productId) &&
      Number.isSafeInteger(item.unitPriceCents) && item.unitPriceCents >= 0 &&
      Number.isSafeInteger(item.quantity) && item.quantity > 0,
    "failed-precondition", "Invalid order items.");
    ids.add(item.productId);
    return sum + item.unitPriceCents * item.quantity;
  }, fee);
  requireCondition(Number.isSafeInteger(total) && total <= 2_147_483_647,
    "failed-precondition", "Invalid order total.");
  return total;
}

function frozenAgreement(order, ownerId) {
  const terms = order.agreedTerms;
  requireCondition(terms && Number.isSafeInteger(terms.revision) && terms.revision >= 0 &&
    terms.revision === (order.revision ?? 0) && terms.feeCents === order.commissionCents &&
    ((terms.proposerId === order.requesterId && terms.acceptedBy === ownerId) ||
      (terms.proposerId === ownerId && terms.acceptedBy === order.requesterId)) &&
    terms.totalCents === acceptedTotal(order, terms.feeCents),
  "failed-precondition", "Both participants must accept the same order terms.");
  return terms;
}

async function negotiateOrder(db, uid, input, action) {
  const { orderId, operationId, expectedRevision } = input ?? {};
  requireCondition(validDocumentId(orderId) && validDocumentId(operationId) &&
    Number.isInteger(expectedRevision) && expectedRevision >= 0 && expectedRevision < 2_147_483_647,
  "invalid-argument", "Invalid negotiation request.");
  const terms = input.terms;
  const decision = input.decision;
  if (action === "propose") {
    requireCondition(terms && Number.isSafeInteger(terms.feeCents) && terms.feeCents >= 0 &&
      typeof terms.location === "string" && terms.location.trim().length > 0 &&
      terms.location.length <= 1000 && Number.isSafeInteger(terms.atMillis) &&
      terms.atMillis > 0 && terms.atMillis <= 253402300799999,
    "invalid-argument", "Invalid proposed terms.");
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
    requireCondition(trip && trip.ownerId !== order.requesterId &&
      [order.requesterId, trip.ownerId].includes(uid), "permission-denied", "Only participants can negotiate.");
    if (previous.exists) {
      requireCondition(previous.data().signature === signature, "invalid-argument", "Operation ID was reused.");
      return {};
    }
    const revision = order.revision ?? 0;
    const persisted = offerDoc.data();
    const offer = persisted?.revision === revision ? persisted : {
      revision, proposerId: order.requesterId, feeCents: order.commissionCents,
      location: trip.handoffLocation?.name, at: trip.returnAt ?? trip.scheduledAt, status: "OPEN",
    };
    requireCondition(order.status === "PENDING" && trip.status === "PUBLISHED" &&
      !payment.exists && !refund.exists && offer.status === "OPEN" && revision === expectedRevision,
    "aborted", "This offer is no longer current.");
    requireCondition(uid !== offer.proposerId, "permission-denied", "Wait for the other participant.");
    if (action === "propose") {
      requireCondition(terms.atMillis > Date.now() && terms.atMillis >= trip.scheduledAt.toMillis(),
        "invalid-argument", "Handoff is before the trip.");
      acceptedTotal(order, terms.feeCents);
      tx.update(orderRef, { revision: revision + 1 });
      tx.set(offerRef, { revision: revision + 1, proposerId: uid, feeCents: terms.feeCents,
        location: terms.location, at: Timestamp.fromMillis(terms.atMillis), status: "OPEN" });
    } else {
      const accepted = decision === "ACCEPT";
      const type = accepted ? "ORDER_ACCEPTED" : "ORDER_REJECTED";
      if (accepted) {
        if (trip.capacity !== undefined) {
          requireCondition(Number.isSafeInteger(trip.capacity) && trip.capacity > 0 &&
            Number.isSafeInteger(trip.acceptedOrderCount) && trip.acceptedOrderCount >= 0,
          "failed-precondition", "Invalid trip capacity.");
          requireCondition(trip.acceptedOrderCount < trip.capacity,
            "resource-exhausted", "Trip is full.");
          tx.update(tripDoc.ref, { acceptedOrderCount: FieldValue.increment(1) });
        }
        requireCondition(offer.at?.toMillis() > Date.now() && typeof offer.location === "string" &&
          offer.location.trim().length > 0, "aborted", "The offer handoff has expired.");
        const agreement = { revision, proposerId: offer.proposerId, acceptedBy: uid,
          feeCents: offer.feeCents, location: offer.location, at: offer.at,
          totalCents: acceptedTotal(order, offer.feeCents) };
        tx.update(orderRef, { status: "ACCEPTED", commissionCents: offer.feeCents,
          agreedTerms: agreement, paymentProvider: "stripe" });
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
