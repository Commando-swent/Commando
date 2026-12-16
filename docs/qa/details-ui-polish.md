# Details screens in the Home visual language

Based on `main` at `9402a5ce`. AI assistance: OpenAI Codex.

## Visual direction

Use the actual Home assets and palette: Plus Jakarta Sans, large editorial store
names, forest-green surfaces, lime accents, the Command'o mark, groceries/scooter
illustrations, and the campus vector renderer. Decorative contour rings give the
hero depth without introducing another visual identity or an asset dependency.

- **Trip:** illustrated run header with persisted status, prominent times, capacity,
  public handoff map, separate creator card, and a full-width ordering action.
- **Order:** illustrated store header, shopping time, a basket styled as a ticket
  with dashed separators and a lime commission block, followed by the public
  handoff map. Tracking, payment and private coordination keep their existing gates.
- **Map accuracy:** the map represents the stored public handoff location only. No
  GPS subscription or live-position claim is introduced. Off-campus/invalid points
  retain the textual location without drawing a false campus marker. Negotiation
  continues to hide the public handoff context where it previously did.
- **Accessibility:** titles wrap, illustrations are decorative, Back stays outside
  the scrolling body, and trip actions have a minimum height of 52 dp. Existing
  dates, amounts, statuses and action eligibility are retained.

## Fixture comparison

These are Robolectric renders rather than captures from a physical device. The
English/French fixtures use 412 × 915 dp; accessibility fixtures use 320 × 740 dp
and 200% font size. Before/after use identical data. Optional creator content is
covered by existing trip tests but absent from these minimal fixtures.

| Screen | Original main | Current design |
| --- | --- | --- |
| Trip, English | [Before](../screenshots/details-polish/before/trip-en.png) | [After](../screenshots/details-polish/after/trip-en.png) |
| Trip, French | [Before](../screenshots/details-polish/before/trip-fr.png) | [After](../screenshots/details-polish/after/trip-fr.png) |
| Order, English | [Before](../screenshots/details-polish/before/order-en.png) | [After](../screenshots/details-polish/after/order-en.png) |
| Order, French | [Before](../screenshots/details-polish/before/order-fr.png) | [After](../screenshots/details-polish/after/order-fr.png) |

Accessibility renders: [Trip](../screenshots/details-polish/after/trip-large-fr.png),
[trip action after scrolling](../screenshots/details-polish/after/trip-large-fr-action.png),
[order](../screenshots/details-polish/after/order-large-fr.png).

## Validation scope

The screenshot suite verifies the exact trip callback and cancellation dismissal
without mutation, plus off-campus fallback and negotiation map visibility. Existing
suites exercise offline/full/closed trips, owner transitions, negotiation, private
handoff, receipts and payment gates. Exact final results are recorded in the PR.
Tests scroll to content where the richer design now requires it; action eligibility
and callback checks remain in place.

No physical-device journey or full-app suite was performed. The user's running app
and Android Studio checkout were left untouched. No backend, persistence, domain
model, Firebase configuration or dependency changes. Human visual review is required.

Final local validation: **202 tests pass**, zero failures/errors/skips across the
8 visual/accessibility/map cases and 194 existing trip/order/payment/negotiation/
handoff/receipt tests. `ktfmtCheck`, `:app:lintDebug`, `:app:assembleDebug` and
`git diff --check` pass. The enlarged clock is decorative for accessibility; the
full localized timestamp remains available once to screen readers. Time tiles
stack when the font scale exceeds 130%.

## Android journey follow-up

The CI device (API 34, 320 × 640 at 160 dpi) failed `AppJourneyTest` at line 158:
its handoff visibility assertion assumed the location was in the first viewport.
The journey now scrolls to the exact handoff text before asserting visibility.
The assertion and the rest of the journey are preserved.

The complete instrumented `AppJourneyTest` passes locally: **1 test, 15.905 s**,
on a separate fresh API 37 ARM emulator using the same 320 × 640 / 160 dpi
viewport. It uses the existing injected fake repositories, not production OAuth
or Firebase persistence. Normal `ktfmtCheck` and test-APK assembly pass.
The local coverage APK initially could not start (missing JaCoCo Offline runtime);
the native UI run used a temporary Gradle init script disabling coverage locally.
No coverage setting, test assertion or CI configuration was disabled in the repo.
CI must still validate the regular API 34 coverage-enabled build.
