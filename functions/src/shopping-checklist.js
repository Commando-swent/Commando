// AI assistance: OpenAI Codex; Claude Code. Atomic per-line shopping progress for #593/#621;
// skipped items (#655).
const { createHash } = require("node:crypto");
const { FieldValue } = require("firebase-admin/firestore");
const { requireCondition, validDocumentId } = require("./payment-contract");

const hash = (value) => createHash("sha256").update(value).digest("hex");
const same = (left, right) => JSON.stringify(left) === JSON.stringify(right);
const byText = (left, right) => left.localeCompare(right);

/** Validates the exact payload and derives every deterministic key before any read. */
function parseRequest(input) {
  const { tripId, productId, purchased, operationId, lines } = input ?? {};
  requireCondition(input && same(Object.keys(input).sort(byText),
    ["lines", "operationId", "productId", "purchased", "tripId"]),
  "invalid-argument", "Only shopping-list progress fields are accepted.");
  requireCondition(validDocumentId(tripId) && validDocumentId(operationId) &&
    typeof productId === "string" && productId.trim() === productId &&
    /^[^:\s]+:.+/.test(productId) && typeof purchased === "boolean" &&
    Array.isArray(lines) && lines.length > 0,
  "invalid-argument", "Provide a valid checklist operation.");
  const requested = new Map();
  for (const line of lines) {
    requireCondition(line && same(Object.keys(line).sort(byText), ["expectedVersion", "orderId"]) &&
      validDocumentId(line.orderId) && Number.isSafeInteger(line.expectedVersion) &&
      line.expectedVersion >= 0 && !requested.has(line.orderId),
    "invalid-argument", "Checklist lines must be unique and versioned.");
    requested.set(line.orderId, line.expectedVersion);
  }
  const ids = [...requested.keys()].sort(byText);
  const lineKeys = ids.map((orderId) => hash(orderId + "/" + productId));
  const expectedVersions = Object.fromEntries(lineKeys.map((key, i) => [key, requested.get(ids[i])]));
  return { tripId, productId, purchased, operationId, ids, lineKeys, expectedVersions,
    storeId: productId.slice(0, productId.indexOf(":")), itemKey: hash(productId) };
}

/** Rejects unless every line is an ACCEPTED, Stripe-confirmed, unskipped line of the owner's trip. */
async function requireEligibleLines(tx, db, uid, request) {
  const { tripId, productId, storeId, ids, itemKey } = request;
  // Read in the transaction, so an order cancelled before the commit aborts the write.
  const [tripDoc, ...snapshots] = await tx.getAll(db.doc("trips/" + tripId),
    ...ids.flatMap((orderId) => [db.doc("orders/" + orderId), db.doc("payments/" + orderId),
      db.doc(`orders/${orderId}/replacementProposals/${itemKey}`),
      db.doc(`orders/${orderId}/skippedItems/${itemKey}`)]));
  const trip = tripDoc.data();
  requireCondition(trip?.ownerId === uid, "permission-denied", "Only the trip owner can shop.");
  requireCondition(Array.isArray(trip.storeIds) && trip.storeIds.includes(storeId),
    "failed-precondition", "The product does not belong to this trip.");
  ids.forEach((orderId, index) => {
    const [order, payment, proposal, skip] =
      snapshots.slice(index * 4, index * 4 + 4).map((doc) => doc.data());
    requireCondition(order?.tripId === tripId && order.status === "ACCEPTED" &&
      order.requesterId !== uid && Array.isArray(order.items) &&
      order.items.filter((item) => item?.productId === productId).length === 1,
    "failed-precondition", "An order line is no longer eligible.");
    requireCondition(payment?.provider === "stripe" && payment.status === "CONFIRMED" &&
      payment.orderId === orderId && payment.requesterId === order.requesterId,
    "failed-precondition", "Stripe has not confirmed this order.");
    requireCondition(!skip && (!proposal ||
      (proposal.productId === productId && proposal.response === "ACCEPTED")),
      "failed-precondition", "The item is skipped or its replacement is unresolved.");
  });
}

/** Returns the line's next version after checking its stored shape and compare-and-set version. */
function nextVersion(current, orderId, expected) {
  requireCondition(!current || (current.orderId === orderId &&
    Number.isSafeInteger(current.version) && current.version > 0 &&
    typeof current.purchased === "boolean" && validDocumentId(current.lastOperationId)),
  "data-loss", "Stored line progress is malformed.");
  requireCondition((current?.version ?? 0) === expected, "aborted",
    "Shopping progress changed. Refresh before retrying.");
  return expected + 1;
}

/** Replays a matching receipt, or checks eligibility and writes the line group and a new receipt. */
async function applyOperation(tx, db, uid, request, groupRef, operationRef) {
  const { productId, storeId, purchased, operationId, ids, lineKeys, expectedVersions, itemKey } =
    request;
  const [operationDoc, groupDoc] = await tx.getAll(operationRef, groupRef);
  const operation = operationDoc.data();
  if (operation) {
    requireCondition(operation.actorId === uid && operation.itemKey === itemKey &&
      operation.purchased === purchased && same(operation.lineKeys, lineKeys) &&
      same(operation.expectedVersions, expectedVersions),
    "invalid-argument", "This operation ID belongs to another intent.");
    return { resultVersions: operation.resultVersions };
  }
  await requireEligibleLines(tx, db, uid, request);
  const group = groupDoc.data();
  requireCondition(!group || (group.productId === productId && group.storeId === storeId &&
    group.lines && typeof group.lines === "object" && !Array.isArray(group.lines)),
  "data-loss", "Stored checklist progress is malformed.");
  const stored = group?.lines ?? {};
  const updated = { ...stored };
  const resultVersions = {};
  ids.forEach((orderId, index) => {
    const key = lineKeys[index];
    const version = nextVersion(stored[key], orderId, expectedVersions[key]);
    updated[key] = { orderId, purchased, version, lastOperationId: operationId,
      updatedAt: FieldValue.serverTimestamp() };
    resultVersions[orderId] = version;
  });
  tx.set(groupRef, { productId, storeId, lines: updated, updatedAt: FieldValue.serverTimestamp() });
  tx.create(operationRef, { actorId: uid, itemKey, lineKeys, purchased, expectedVersions,
    resultVersions, createdAt: FieldValue.serverTimestamp() });
  return { resultVersions };
}

async function setShoppingChecklistPurchased(db, uid, input) {
  const request = parseRequest(input);
  const checklist = db.doc("shoppingChecklists/" + request.tripId);
  const groupRef = checklist.collection("lineGroups").doc(request.itemKey);
  const operationRef = checklist.collection("operations").doc(request.operationId);
  return db.runTransaction((tx) => applyOperation(tx, db, uid, request, groupRef, operationRef));
}

module.exports = { setShoppingChecklistPurchased, hash };
