# Session cache

<!-- AI assistance: Claude Code drafted this page (#394, sub-issue #428). -->

`SessionCache` keeps data the server already confirmed, with the time it was confirmed, so a
screen can show it while the server cannot be reached. Each signed-in account gets its own cache.

## Contract

- `rememberSessionDependencies` creates one cache per account, bound to the session identity
  (`orders::currentUserId`). Pass `session.cache` from `AuthenticatedApp` through the route to the
  ViewModel, like the repositories.
- Store only values the server confirmed: results read with `Source.SERVER` (as the order
  repository does), or snapshots whose `metadata.isFromCache` and `metadata.hasPendingWrites` are
  both false. A Firestore result served from its local cache, or holding local writes the server
  has not confirmed yet, is not a confirmation and must not be stored.
- Create keys with `SessionCache.key<T>(name)`, for example `key<Order>("order/$id")`. A key's
  type is part of its identity, so two keys with the same name and different types never share an
  entry.
- As soon as the account signs out or changes, the cache is emptied for good: `get` returns `null`,
  `put` returns `false` and `remove` does nothing. In-app sign-out closes it directly, so even a
  quick sign-in back cannot revive it. The next account starts with a new, empty cache. `put` returning `false` means the session ended: drop the result, do not show it.
- Every operation runs under one lock, so a write can never land after the cache was closed.
- Tests use a real `SessionCache { uid }` with a variable `uid`.

## Example

`Content` and `Unavailable` stand for the screen's own UI states.

```kotlin
private val orderKey = SessionCache.key<Order>("order/$orderId")

fun load() = viewModelScope.launch {
  when (val result = repository.getOrderById(orderId)) { // Reads with Source.SERVER.
    is OrderResult.Success -> {
      // False once the session has ended: this response belongs to the previous account.
      if (!cache.put(orderKey, result.data)) return@launch
      _state.value = Content(result.data, stale = false)
    }
    is OrderResult.Error -> {
      // Only Unknown may fall back. Definitive errors (NotFound, PermissionDenied, ...) are shown
      // and invalidate the cached entry.
      if (result.error != OrderError.Unknown) cache.remove(orderKey)
      val cached = cache.get(orderKey).takeIf { result.error == OrderError.Unknown }
      _state.value = cached?.let { Content(it.value, stale = true, confirmedAt = it.confirmedAt) }
          ?: Unavailable(result.error)
    }
  }
}
```

`OrderError.Unknown` covers both an unreachable server (`NETWORK_UNAVAILABLE`) and unexpected
failures: the order repository does not tell them apart. Both are shown as stale data with its
confirmation time, never as current. A feature that must distinguish them needs a dedicated network
error in its repository first.

## Limits

- Memory only: the cache is lost when Android stops the app, and nothing is written to disk.
- It does not replace Firestore's own offline cache, which is shared by all accounts on the
  device. Do not read private data from it without checking its owner against the session: destructive
  purging is currently disabled (see below).
- Showing cached data never proves it is current; always mark it as stale with `confirmedAt`.

## Trip details reads

<!-- AI assistance: OpenAI Codex (#391 / #392). -->

`TripRepository.getTripById` requires a server read and rejects snapshots containing pending
local writes. An offline SDK cache hit therefore returns `TripError.NetworkError`, not success
or `NotFound`. A successful read can populate the account-scoped session cache after the caller
checks its session. Retrying after reconnection must confirm the trip again before enabling live
actions or updating the confirmation time.

Trip Details retains previously confirmed data on `NetworkError` (including an
unconfirmed pending-write snapshot) or `Unknown`, visibly stale and with its original timestamp.
`NotFound`, `PermissionDenied` and `InvalidData` must invalidate that trip's entry. Cancellation
propagates to the caller. After a transient reconnect failure, the saved view offers Retry. Live actions require a confirmed server read. By-ID publication
reconciliation and transition prechecks also require confirmation; they cannot report cached
success while offline.

## Trips across accounts

<!-- AI assistance: Claude Code (#463). -->

Firestore's local cache is shared by every account on the device, so each layer guarantees
something different for trips (#390, #391, #392):

- **Session binding.** `TripRepositoryFirestore` takes the session identity
  (`orders::currentUserId`, null once auth no longer matches the account) and checks it before
  every read and write, and again when the result arrives. A call after sign-out or an account change, or a late
  response from the previous session, returns `PermissionDenied` and no data. `transitionTrip`
  also checks before its write. `observeUpcomingTrips` emits `PermissionDenied` (and stops on the
  next listener event) once the session changes. A `PermissionDenied` after the session ended may
  hide a write that already happened, so it must never be read as "not created".
- **Server reads.** By-ID reads and both trip lists use `Source.SERVER` and reject snapshots that
  are from cache or hold pending writes; the live feed drops such snapshots. Offline, the result
  is `NetworkError`, never another account's cached trips. `getMyTrips` also drops any decoded trip
  whose owner is not the session account.
- **Security rules.** The server decides what an account may read: a list returns PUBLISHED trips
  or the reader's own; a by-ID get returns any status (requesters keep their trip after it closes,
  #449), so `getTripById` adds no owner check of its own.

Limit: the previous account's trips can stay in Firestore's disk cache (see the purge below). The
app never reads them from there, but anyone with access to the app's storage could.

## Firestore cache purge on sign-out

<!-- AI assistance: Claude Code (#464); OpenAI Codex for the disabled production policy. -->

**Destructive purging is disabled in production.** `FirestoreCachePurger` defaults
`destructivePurgeEnabled` to false, including the process-wide instance used by `MainActivity`.
The flag is an internal constructor seam for testing the dormant machinery, not a runtime setting.

Sign-out still freezes the session identity and the write gate, closes the in-memory
session cache after successful authentication sign-out, and clears authenticated navigation.
The production purger logs the skip and calls auth sign-out without resolving Firestore,
waiting for pending writes, terminating its instance or clearing persistence. A failed sign-out
restores the write guards. Offline sign-out does not wait for the network.

This policy intentionally retains Firestore's disk cache and queued writes. It survives process
restarts even when an account-marker commit failed and the last persisted record lacks that
account. It also prevents an already-admitted write from being erased after a pending-write
snapshot: production never starts that snapshot or the destructive purge.

Account tracking remains best-effort bookkeeping, not permission to admit a write safely.
Synchronous `commit()` is retained because its Boolean result is needed; the KTX edit helper
discards it. Reads of preference sets are copied into immutable snapshots. Unknown history on an
updated install remains unknown, and the purger is shared across activity recreation.

### Prerequisites before enabling destructive purging

Both must land before the production default can change (the second has):

1. Durable write admission: before an account can enqueue writes, persist its uncertainty marker
   successfully or durably disable purging. An in-memory `trackingLost` flag alone cannot survive
   a failed commit followed by process death.
2. Done in #542: `FirestoreWriteGate`. Every queued write (`set`, `delete`, batches; transactions
   are not queued offline) is handed to the SDK inside `enqueue`, under the same lock as `freeze()`.
   The SDK queues the write and `waitForPendingWrites` on one serial worker before returning, so a
   write handed off before the freeze is counted by the check, and one attempted after it is
   refused with UNAUTHENTICATED. Repositories may check their session and suspend before
   `enqueue`; admission is only final there. The gate is process-wide, like the cache it protects.

Until then, #464's disk-erasure acceptance criterion is **not complete**. This PR is safe staging
of the sign-out infrastructure, not completion of destructive cache cleanup. Existing ownership
and server-read protections remain necessary; they do not erase cached documents from disk.

### Dormant purge machinery and tests

Tests explicitly opt in to exercise the bounded pending-write check, per-account history,
termination/clear ordering, cancellation and the next-session gate. These opt-in tests are not
proof that production purging can be enabled before the prerequisites above.

The two-account emulator regression uses each actual Firebase UID for both `track()` and
`signOut()`. Bob's marker is removed after his check; Alice's pending marker is therefore the
reason her queued write survives. After Alice reconnects, the test verifies server persistence
and a successful opt-in purge, demonstrating that no stale Bob marker masks the result.

Separate production-default tests verify sign-out and the next session without destructive
operations, restart after a failed marker commit from the last persisted state, a late admitted
writer, and retention of the persistent Firestore cache on the emulator.
