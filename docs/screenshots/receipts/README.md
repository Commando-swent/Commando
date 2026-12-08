# Receipt and settlement UI captures

Captured from production `OrderDetailsScreen` and `ReceiptPanel` composables for this receipt-review revision, on an Android 14 / API 34 emulator. Eight temporary instrumented capture cases passed; the capture harness is not included in the application.

These are isolated presentation fixtures, not a live camera/gallery upload, Firestore journey or Stripe sandbox operation. The synthetic receipt is visibly marked as test data. The CHF 5.50 receipt plus CHF 1.50 commission yields the CHF 7.00 final amount; the original CHF 8.40 capture yields a CHF 1.40 partial refund.

- `owner-upload.png`: Commando camera and gallery actions, before attachment.
- `owner-receipt.png`: receipt displayed with Commando upload actions.
- `requester-receipt.png`: requester read-only receipt view, without upload actions.
- `requester-receipt-fr.png`: the same requester view with French resources.
- `settlement-confirmed.png`: confirmed final amount and partial refund.
- `owner-save-error-fr.png`: distinct French save-failure feedback with camera/gallery retry actions.
- `owner-settlement-uncertain.png`: the Commando is directed to handoff preparation while a status read remains available.
- `settlement-refresh-error-fr.png`: uncertain settlement and failed refresh, preserving the known payment and retry action, in French.

AI assistance: OpenAI Codex prepared the sample-state capture harness and this documentation.
