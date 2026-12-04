# Negotiation adapter (#551)

AI assistance: OpenAI Codex. No production deployment is performed by this PR.

Main #585 already supplies trusted `proposeOrderTerms` / `respondToOrderTerms`
transactions, operation receipts and participant-only `orderOffers` reads. This
adapter reuses them rather than creating a second negotiation schema. Writes
carry the original operation ID/revision/payload. Afterwards a read-only Firestore
transaction loads order/trip/offer coherently from the server. Stale writes map
to AlreadyDecided with the current order; uncertain writes remain Unknown and
must reuse the operation identity. Cancellation propagates and session changes
discard late responses. No local price is injected into checkout.

The existing #541 UI is activated locally through MainActivity. Only persisted
`agreedTerms` with matching participants/revision/fee/total constitute agreement;
a legacy accepted order does not fabricate one. The payment backend validates
and freezes the same total. Existing receipt/cancellation paths stay separate.

Coordinate this schema with Marwa’s #550 before merge/production activation: her planned rule
changes must preserve these callable transactions and participant reads. Do not
claim #550 is implemented by this Android adapter. Real two-account EN/FR
negotiation-to-Stripe validation and deployment compatibility remain release
checks; local scripted tests are not that device journey.
