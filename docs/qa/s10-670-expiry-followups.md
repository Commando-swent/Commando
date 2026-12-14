# Unpaid-expiry follow-ups — #670

AI assistance: OpenAI Codex prepared the investigation, fix and regression tests.

Investigation baseline: `f00cd255`; integration base: `d36889cc` (merged #720).
Implementation PR: [#756](https://github.com/Commando-swent/Commando/pull/756).
The PR records the exact final revision, CI run and observed test results. No personal time is
inferred from automated execution.

## #754 — capacity on returning to Trip Details

The historical API 34/API 37 journeys in #670 confirmed that expiry released persisted capacity,
but Trip Details needed reopening to display it. Its route refreshed names and earnings on resume,
while the retained TripDetailsViewModel loaded the trip only on construction/retry/connectivity.

`returningFromIncomingOrdersRefreshesReleasedTripCapacity` recreates that stale back-stack state
through the real Compose graph: open a trip with one remaining place, visit Incoming Orders,
replace the confirmed repository trip with two remaining places, then return with Back. This is a
route regression using a fake repository, not a fresh native expiry journey.

The fix uses the existing resume helper to reload the trip. Navigation owns the initial load too;
other callers retain immediate loading by default. Existing session guards, confirmed offline
copies and in-progress transition handling are reused. No expiry write, counter, reliability,
payment policy, repository contract, Firestore rule or deployment changes.

## #755 — Orders loading after account switch

The original API 34 observation has no established root cause. The new
`replacementAccountCanRetryOrdersWithoutRestartOrPreviousAccountRows` regression exercises the
real Compose account graph with session-bound fake repositories: Alice loads her row, Bob replaces
the account, Bob's reads return NetworkError until explicit server recovery, and Retry must show
only Bob's row without an
app restart. It does not exercise Firebase cache purging or the real authentication UI.

No account-switch production fix is selected without a reproduced defect. Keep #755 open for the
original two-verified-account APK scenario, including sign-out/cache purge and a return to a
requester with stored orders. Existing native AccountIsolationJourneyTest and offline-history
journeys provide additional CI coverage with their own documented scope.

## Validation boundary

The initial test-only revision is `967c3a48`. Its capacity regression failed on the unchanged
application code: after Back, the node for `2 places left` was absent.
[Baseline run](https://github.com/Commando-swent/Commando/actions/runs/49327009666). Final test outcomes
and the exact fixed revision are recorded in PR #756. Kotlin formatting and diff checks are performed locally; app builds and tests run in CI
because this Windows machine has under 1 GB free. No new local APK/device journey, deployed-project
validation or manual test success is claimed. The user explicitly deferred local device checks for now. Final APK return-to-capacity validation
and the historical account-switch reproduction remain outstanding.
