# Negotiation adapter (#551)

AI assistance: OpenAI Codex, review fixes by Claude Code. No production deployment is performed by this PR.

Main #585 already supplies trusted `proposeOrderTerms` / `respondToOrderTerms`
transactions, operation receipts and participant-only `orderOffers` reads. This
adapter reuses them rather than creating a second negotiation schema. Writes
carry the original operation ID/revision/payload. Afterwards a read-only Firestore
transaction loads order/trip/offer coherently from the server. Stale writes map
to AlreadyDecided with the current order; a deterministic server refusal
(INVALID_ARGUMENT, FAILED_PRECONDITION) maps to InvalidData so the pending action
is cleared; only transport failures remain Unknown and must reuse the operation
identity. Cancellation propagates and session changes
discard late responses. No local price is injected into checkout.

The existing #541 UI is activated locally through MainActivity. Only persisted
`agreedTerms` with matching participants/revision/fee/total constitute agreement;
a legacy accepted order does not fabricate one. The client decoder mirrors the
#550 backend invariants: exact offer/agreement schemas, integral revisions and
fees, and a handoff timestamp after the epoch (a past handoff stays readable).
The initial order terms are used only when no offer exists or when a valid OPEN
offer was superseded by a requester edit; malformed or future offers fail closed.
Editing stays available during negotiation: an edit advances the order revision. The payment backend validates
and freezes the same total. Existing receipt/cancellation paths stay separate.

This branch includes Marwa’s #594 (#550) backend invariants and must merge after
it; the only extra backend check rejects accepting a handoff that now precedes a
moved trip. Do not claim #550 is implemented by this Android adapter. Real two-account EN/FR
negotiation-to-Stripe validation and deployment compatibility remain release
checks; local scripted tests are not that device journey.
