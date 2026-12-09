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

## Real photographed receipt sample

`requester-real-receipt.png` was captured on the API 34 emulator with the
production Order Details screen and ReceiptPanel, in read-only requester mode.
The input is an actual photograph, not the synthetic ticket in the earlier
state fixtures. The native capture used the production ReceiptPhotoEncoder:
maximum side 1600 pixels, greyscale JPEG, 148,234 bytes (below 200 KiB).
The exact encoded image is `real-receipt-encoded.jpg`.

Source: [Grocery Store Receipt in Vienna](https://commons.wikimedia.org/wiki/File:Grocery_Store_Receipt_in_Vienna.jpg)
by Grandmaster Huon, licensed [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/).
Encoding removes source EXIF metadata. Only the encoded image and device capture
are included here.

This is an isolated UI fixture with a public example receipt in EUR; it is not
Yasmine's purchase and does not correspond to the fixture order's CHF amounts.
Receipt amounts are not extracted by OCR. This capture does not demonstrate
upload persistence, camera/gallery interaction or a Stripe sandbox payment;
those paths have separate tests and the integrated sandbox journey is pending.

Capture validation: one temporary Android instrumentation capture passed;
encoded-size/dimension checks passed, requester upload actions were absent,
and the screenshot was visually inspected. The temporary capture harness and
original image are not shipped in the application.

## Follow-up review screenshots

All nine native API 34 capture cases passed after the follow-up review fixes.
The receipt now uses the shared OrderDetailsCard and section-label style, with
localized uppercase headings. The French settlement refresh failure uses the
same theme error color as receipt failures. Every capture above was refreshed.
The public-photo provenance and isolated-fixture limitations still apply.
