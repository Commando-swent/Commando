# Unpaid-expiry follow-ups — #670

AI assistance: OpenAI Codex prepared the investigation, fixes and regression tests.

Implementation and final CI evidence are tracked in [PR #756](https://github.com/Commando-swent/Commando/pull/756), integrated with main `0e101f94` (#758). The assignee will record personal time herself at sprint end.

## #754 — capacity on returning to Trip Details

The historical API 34/API 37 journeys confirmed persisted capacity was released, but returning to Trip Details retained the old value. The test-only baseline `967c3a48` reproduces the stale back-stack value on unchanged sources ([baseline run](https://github.com/Commando-swent/Commando/actions/runs/49327009666)).

Trip Details now uses the existing resume helper. Navigation owns the initial read and other callers retain immediate loading. Resume keeps live content visible during reads and transient failures, skips open owner confirmations, and preserves confirmations opened during a read while the trip status still permits them. Confirming a transition cancels the in-flight read. Connectivity changes retain the existing offline fallback, and definitive read errors invalidate content.

Unit tests cover deferred loading, open confirmations, transient read failures, remote status changes, cached confirmation times and read/write ordering. The native API 34 journey opens Trip Details/Incoming Orders, invokes the authenticated expiry callable against a fixed overdue demo order, confirms accepted count 2 → 1, then returns with Back to see two places without reopening.

The native test invokes expiry through the SDK. The historical #715 manual journey covers the unchanged Order Details close action. Backend expiry policy, counters, reliability and payment writes are outside this fix.

## #755 — Orders after account switch

Yasmine’s [original review](https://github.com/Commando-swent/Commando/pull/715#pullrequestreview-6312948251) identifies the local variant `com.commando.app.local`, API 34, with APK SHA-256 `3d64db66a9855448e3d37d41014edeea82ebc151b201b61cff472d624e5e329e`. The exact historical sign-in sequence was not recorded.

The native regression reproduced a configuration defect on `4cc234dd`. After Alice’s sign-out purges the cache, Firestore termination unregisters the SDK instance. Its replacement loses `10.0.2.2:8080` and uses `firestore.googleapis.com`. Retry cannot reapply startup configuration. [Failing native run](https://github.com/Commando-swent/Commando/actions/runs/49556898932).

The purger now restores settings before releasing admission and write gates, including after failed persistence clearing. Durable tracking and pending-write checks still govern deletion. Two named unit tests verify successful and failed clearing, with restoration while both gates remain active.

The native journey signs verified Alice/Bob accounts in through the real UI. It checks actual SDK replacement and the endpoint, disables Firestore networking for Bob’s initial Orders read, then enables it and uses Retry. Only Bob’s stored order and profile name may appear. This native journey replaces the earlier fake-repository account test. Existing late-result/session tests remain part of the full suite.

## Evidence and limits

The CI artifact `expiry-followup-journeys` retains JUnit results and passing screenshots, installed APK SHA-256 and device fingerprint. PR #756 records final results for its exact commit. Earlier native setup timeouts came from a test helper that omitted scrolling Welcome’s login action and were corrected before the endpoint reproduction.

Local pre-purge-fix APK assembly and installation passed, but the emulator exhausted the disk budget before a complete local journey. Final checks run through the existing CI Android/Auth/Firestore/Functions profile. Deployed-project verification and external-user testing remain separate work under #684.
