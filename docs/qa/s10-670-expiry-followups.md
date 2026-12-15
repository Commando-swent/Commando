# Unpaid-expiry follow-ups — #670

AI assistance: OpenAI Codex prepared the investigation, fix and regression tests.

Investigation baseline: `f00cd255`; integration base: `0e101f94` (merged #758).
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
route regression using a fake repository. The native
`backFromIncomingOrdersShowsCapacityReleasedByTrustedExpiry` also passes on API 34: it opens the
real trip/incoming-order routes, invokes the real authenticated expiry callable on an explicitly
seeded, already overdue demo order, confirms the server accepted count becomes one, and returns
with Back to see two places. This test invokes the callable through the SDK rather than tapping
Order Details' close button; the historical #715 manual journey covers that unchanged action.

The fix uses the existing resume helper to refresh the trip without blanking live content.
Resume skips an open owner confirmation, and transient read errors keep the live trip visible.
An owner write cancels an in-flight refresh. Confirmed connectivity loss still shows the saved
offline copy, and definitive read errors invalidate the old content. Navigation owns the initial load too;
other callers retain immediate loading by default. Existing session guards, confirmed offline
copies and in-progress transition handling are reused. No expiry write, counter, reliability,
payment policy, repository contract, Firestore rule or deployment changes.

## #755 — Orders loading after account switch

The [historical API 34 review](https://github.com/Commando-swent/Commando/pull/715#pullrequestreview-6312948251)
identifies the local variant `com.commando.app.local` (APK SHA-256
`3d64db66a9855448e3d37d41014edeea82ebc151b201b61cff472d624e5e329e`). This variant configures
Firestore with a non-default endpoint. The review does not give the exact authentication sequence.
The native test replaces the earlier fake-repository journey and exercises the same retry and
account isolation behavior through the real authentication UI and Firebase SDK.

The real Android authentication/purge regression reproduced a concrete configuration defect on
current main in `4cc234dd`: after Alice signs out, the purger terminates and unregisters the
Firestore SDK instance. The next instance loses `10.0.2.2:8080` and uses
`firestore.googleapis.com`. Retry cannot restore the emulator endpoint; process startup can.
[Failing native run](https://github.com/Commando-swent/Commando/actions/runs/49556898932).
Earlier iterations timed out before authentication because the new test helper omitted scrolling
Welcome's login action; those failures were test setup errors, not application reproductions.

The purger now copies the previous settings onto the replacement instance before releasing the
admission/write gates, including when persistence clearing fails. Pending-write checks, durable
tracking and cache deletion remain unchanged. Unit coverage checks both successful/failed clearing
and restoration while the gates remain active. The native regression signs both verified accounts
in through the real UI, verifies actual SDK replacement and preserved endpoint, disables Firestore
network access for Bob's first Orders load, then enables it and uses Retry without restarting.
Only Bob's stored order/profile name may appear. This establishes the endpoint loss and recovery in
the same class of client used for the original observation.

## Validation boundary

The initial test-only revision is `967c3a48`. Its capacity regression failed on the unchanged
application code: after Back, the node for `2 places left` was absent.
[Baseline run](https://github.com/Commando-swent/Commando/actions/runs/49327009666). Final test outcomes
and the exact fixed revision are recorded in PR #756. Kotlin formatting and diff checks run locally;
final builds/tests run in the existing CI Android/Auth/Firestore/Functions profile because the local
emulator exhausted the disk budget even after cleanup. Local APK assembly and installation passed
before the purge fix, but no completed local journey or deployed-project validation is claimed.
The CI artifact `expiry-followup-journeys` retains JUnit results and, for passing journeys, final
screenshots, installed APK SHA-256 and device fingerprint. The PR records the final CI results.
The assignee will record personal time herself at sprint end.
