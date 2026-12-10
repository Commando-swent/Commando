// AI assistance: OpenAI Codex. Shared trusted-operation identity and retry constraints.
const { randomUUID } = require("node:crypto");
const { HttpsError } = require("firebase-functions/v2/https");
const currency = "chf";
const creationRetryWindowMs = 23 * 60 * 60 * 1000;

function requireCondition(condition, code, message, details) {
  if (!condition) throw new HttpsError(code, message, details);
}

function validDocumentId(id) {
  return typeof id === "string" && id.trim() === id && id.length > 0 &&
    Buffer.byteLength(id) <= 1500 && !id.includes("/") && id !== "." && id !== ".." &&
    !(id.startsWith("__") && id.endsWith("__"));
}

/** Maps provider refund outcomes; an unknown value never proves success or failure. */
function refundStatusFromProvider(status) {
  switch (status) {
    case "succeeded": return "CONFIRMED";
    case "failed":
    case "canceled": return "FAILED";
    case "pending":
    case "requires_action": return "PENDING";
    default: return "UNCERTAIN";
  }
}

function newReservation(now) {
  return { operationId: randomUUID(), reservedAt: now() };
}

function requireSafeCreationRetry(reservation, now) {
  requireCondition(now() - reservation.reservedAt < creationRetryWindowMs,
    "failed-precondition", "Creation could not be reconciled. Contact support before retrying.");
}

module.exports = { currency, creationRetryWindowMs, requireCondition, validDocumentId,
  newReservation, requireSafeCreationRetry, refundStatusFromProvider };
