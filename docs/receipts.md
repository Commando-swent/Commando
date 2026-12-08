# Private receipt photos

`orders/{orderId}/receipts/current` stores `tripId`, a photo blob and server `updatedAt`.
It reuses the 200 KiB photo bound. Only persisted participants may read one receipt;
enumeration and deletion are denied. The verified Commando may attach or replace a
receipt while the order is ACCEPTED or READY_FOR_HANDOFF. Delivery preserves reads.

`ReceiptRepository.save` attaches one photo atomically to up to ten distinct orders
of one trip. Each write independently validates the trip against its persisted order.
A failure leaves no partial attachment; retry writes the same fixed document paths.
The existing session identity and sign-out write gate remain authoritative. Production
rules and repositories are tested on isolated emulators; no deployment is included.

OCR, receipt-line allocation and data-retention changes are outside this increment.

## Final settlement and events

Payment reads expose a validated `FinalSettlement` for PENDING, FAILED, UNCERTAIN and
CONFIRMED outcomes. The existing `finalAmountCents` lifecycle field remains null until
confirmation. Captured amount, identities, revision and refund balance are validated;
an unresolved result never authorizes handoff or cancellation.
