# Order negotiation (#485 / #487)

Proposed shared contract: `OrderNegotiationRepository`, `OrderNegotiation`, `OrderOffer` and
`OrderTerms`. Reuse the existing `OrderResult` and `OrderError` types.

`PendingNegotiation` encodes account/order-scoped operations as Bundle-safe primitives for explicit,
idempotent recovery. This foundation does not enable the feature or supply a Firebase adapter.
Persistence/security belongs to #487; payment execution belongs to #486.

AI assistance: OpenAI Codex.

## Optional application wiring (#504)

Enable `CommandoApp(negotiation = OrderNegotiationIntegration(repositoryFactory))` after #487
supplies its adapter; no production fake is installed. Without it, the legacy flow is preserved.
The order-entry/session-scoped ViewModel restores pending state and refreshes on resume.
The panel replaces pending accept/reject/edit controls and initial fee/handoff to avoid conflicting terms.
Pay requires `snapshot.checkoutOrder != null` and configured payments; the legacy Pay entry is hidden.
A fresh agreement read emits `checkoutReady`, consumed after navigation by the resumed screen using
its current callback. The ViewModel retains no navigation callback. Checkout (#522) receives only
order ID, reloads payment/order/agreement, and displays handoff only for the same order and fee.
Persisted order fields remain the sole price source. Returning refreshes Order Details as before.

Validation: scripted Compose/navigation tests cover acceptance, CHF 6.90 products + CHF 4.50 fee =
CHF 11.40 checkout, competing revisions, hidden premature Pay, optional fallback and compact EN/FR UI.
Focused checkout tests reject mismatched orders/fees, unaccepted offers and unavailable agreements.
These tests do not prove Firebase E2E. Parent #485 still needs the #487 adapter and a real app journey;
merging this frontend PR does not imply parent completion. No Firebase deployment is required here.
Native captures: `docs/screenshots/order-negotiation/`, regenerated in `app/build/reports/order-negotiation/`.
Figma: https://www.figma.com/design/WPmz3r0efh7jF2BQmUTfRt/M2?node-id=1124-19597
