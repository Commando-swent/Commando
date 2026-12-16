# Private receipt photos

`orders/{orderId}/receipts/current` stores `tripId`, a photo blob and server `updatedAt`.
It reuses the 200 KiB photo bound. Only persisted participants may read one receipt;
enumeration and deletion are denied. The verified Commando may attach or replace a
receipt while the order is ACCEPTED or READY_FOR_HANDOFF. Delivery preserves reads.

`ReceiptRepository.save` attaches one photo atomically to up to ten distinct orders
of one trip. Each write independently validates the trip against its persisted order.
A failure leaves no partial attachment; retry writes the same fixed document paths.
The save uses one server transaction: all target orders are read before any receipt is staged.
Unlike an offline-capable batch, a disconnected attempt cannot queue a replacement for replay.
Cancelling the coroutine also fences later transaction callbacks/retries. Session identity and the
sign-out gate are rechecked inside the transaction before staging writes. An online request whose
server outcome is unknown still requires a server read; cancellation cannot undo a committed write.
The existing session identity and sign-out write gate remain authoritative. Production
rules and repositories are tested on isolated emulators; no deployment is included.

OCR, receipt-line allocation and data-retention changes are outside this increment.

## Final settlement and events

Payment reads expose a validated `FinalSettlement` for PENDING, FAILED, UNCERTAIN and
CONFIRMED outcomes. The existing `finalAmountCents` lifecycle field remains null until
confirmation. Captured amount, identities, revision and refund balance are validated;
an unresolved result never authorizes handoff or cancellation.

The backend writes `{orderId}_ORDER_FINAL_AMOUNT` when freezing the amount and
`{orderId}_ORDER_PARTIAL_REFUND` when a positive difference refund is confirmed.
Events share the mutation transaction, use the existing requester inbox/preferences
and open that order. Replays preserve the original event and its timestamp. A zero
difference creates only the final-amount event; neither event contains private image data.

## Attachment privacy and image capture

Issue #572 explicitly allows one receipt photo on one or more orders. The repository retains that capability; the current UI attaches to the selected order only. Every participant of an attached order can see the complete, unredacted image, including any other purchases visible on the paper receipt. There is no per-line allocation or automatic redaction. Do not introduce a multi-order UI without explicitly explaining this disclosure and confirming the intended recipients. Where a ticket contains unrelated purchases, the Commando should select/crop a photo showing only the relevant evidence before uploading it.

Receipt camera capture uses `TakePicture` with a private cache FileProvider URI, not the preview thumbnail contract. The receipt encoder reuses the existing decoder/scaler with its own 1600-pixel greyscale limits and bounded JPEG compression; profile/product photos retain their existing defaults. Successful encoding deletes app-owned camera captures; cancelled captures are deleted immediately, and abandoned cache captures expire after 24 hours when the camera is next opened. No OCR or real provider operation is involved.

On resume, undated orders refresh payment immediately. Dated orders defer their full reload
while a receipt picker or upload is outstanding.
Otherwise returning from the camera can remove the registered launcher or invalidate its single-use
token before the photo is saved (#684). Cancellation releases the deferred reload; a successful
upload runs it after server confirmation. A failed upload retains its error feedback until retry
or a later resume. This can leave dated payment details stale until the next refresh.
The listener restarts on resume. Its initial unconfirmed event also occurs online, so during
attachment the app requests server confirmation. A newer snapshot supersedes that read.
Subsequent unconfirmed events and actual connectivity loss still invalidate the receipt.
A negotiation refresh returning the same order and trip skips a redundant reload during capture.
If a snapshot overlaps an order mutation or read,
its reconciliation read keeps the receipt panel mounted only when both versions allow attachment.
Session loss, offline state and denied access still clear private state immediately.
