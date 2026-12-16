# Trip and order details: visual polish

Based on `main` at `9402a5ce`. AI assistance: OpenAI Codex.

## Design changes

- **Trip details:** a clear page heading, a highlighted store card with persisted trip
  status, and a separate itinerary card. Calendar, clock, handoff and capacity icons
  make the information easier to scan. Creator information has its own card.
- **Order details:** use the app background and quieter outlined surfaces; highlight
  the store name and group articles with the commission in one card. Decorative
  icons and larger section labels improve hierarchy without inventing data.
- Preserve existing action eligibility, navigation callbacks, persisted status,
  offline notices, privacy conditions and payment/negotiation behavior. The shared
  order card surface also applies to negotiation, private handoff and receipt panels.
- Trip actions have a minimum height of 52 dp. Content wraps and remains scrollable;
  the Back control remains outside the scrolling body.

## Fixture comparison

These are Robolectric renders at 412 × 915 dp, not screenshots from the user's
emulator. The fixture, language, font scale and data are identical before/after.
The optional creator panel is covered by existing trip tests, but is absent from
these minimal fixtures.

| Screen | Before | After |
| --- | --- | --- |
| Trip, English | [Before](../screenshots/details-polish/before/trip-en.png) | [After](../screenshots/details-polish/after/trip-en.png) |
| Trip, French | [Before](../screenshots/details-polish/before/trip-fr.png) | [After](../screenshots/details-polish/after/trip-fr.png) |
| Order, English | [Before](../screenshots/details-polish/before/order-en.png) | [After](../screenshots/details-polish/after/order-en.png) |
| Order, French | [Before](../screenshots/details-polish/before/order-fr.png) | [After](../screenshots/details-polish/after/order-fr.png) |

The screenshot suite also renders both screens in French at 320 × 740 dp and
200% font size, scrolls to the trip ordering action and verifies its callback,
and opens/dismisses order cancellation without a mutation. Existing suites cover
cached/closed/full trips, owner transitions, negotiation, private handoff, receipts
and payment gates. Exact results are reported in the PR.

No production configuration, backend, dependency or domain model changes. No
physical-device journey was performed, and the user's Android Studio checkout
and emulator were left untouched. Human visual review is required before merge.

## Validation results

`ktfmtCheck`, `:app:lintDebug` and `:app:assembleDebug` pass. All 200 targeted
tests pass with zero failures, errors or skips: 6 visual/accessibility fixtures,
36 trip details, 46 order details, 21 order payment, 18 handoff/payment gates,
46 negotiation, 12 private handoff and 15 receipt tests. Three existing trip
tests now scroll to actions before checking visibility/callbacks, matching the
taller header; enabled/disabled checks and exact-ID assertions are preserved.

Accessibility renders: [Trip](../screenshots/details-polish/after/trip-large-fr.png),
[trip action after scrolling](../screenshots/details-polish/after/trip-large-fr-action.png),
[order](../screenshots/details-polish/after/order-large-fr.png).
