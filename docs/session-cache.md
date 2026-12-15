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
    is RepositoryResult.Success -> {
      // False once the session has ended: this response belongs to the previous account.
      if (!cache.put(orderKey, result.data)) return@launch
      _state.value = Content(result.data, stale = false)
    }
    is RepositoryResult.Error -> {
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
  device. Do not read private data from it without checking its owner against the session: the
  purge (see below) can be skipped.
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

## Incoming orders

<!-- AI assistance: Claude Code (#621). -->

Incoming orders keeps the owner's last confirmed list of each trip, with the public requester
names resolved for it, under `incomingOrdersKey(tripId)`. Offline, or when `getOrdersForTrip`
returns `NetworkError`, the screen shows that copy with its `confirmedAt`, also when it is empty;
any other error drops it. Reconnecting reads the list again. A list read after the session ended is
neither saved nor shown. My orders and Order details follow the same rule with their own keys.

## Catalogue pages

<!-- AI assistance: Claude Code (#620). -->

`CatalogueViewModel` keeps each confirmed result, with the pages loaded so far, under its trip,
store, category and query. When a first-page read fails with `NetworkError` or `Unknown`, it shows
that copy with its `confirmedAt`; `PermissionDenied` drops it. It reuses the Trip Details entry for
the trip. Offline, search, category changes and loading more are refused, and reconnecting reads
the copy again. The basket is not cached here: it lives in the order session's saved state, for the
same account only.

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

<!-- AI assistance: Claude Code (#464, #542, #549); OpenAI Codex for the earlier disabled policy. -->

Sign-out deletes Firestore's disk cache when no account on the device may still have unconfirmed
writes, so the next account never finds the previous one's documents on disk.

Order:
1. **Admission (#549).** Before an account's repositories exist, `CachePurgeViewModel.admit` adds
   it to the `unconfirmed_uids` record with a synchronous `commit()`, on the IO dispatcher. If
   that fails, the record is removed instead: an unknown history never purges, also after a
   process death. If even that fails, the session does not start and offers a retry or sign-out;
   a retry only passes once the disk has caught up. Meanwhile the App entry shows a progress
   indicator. Only the latest request publishes its result, so an account switch is safe. The
   record counts as known only with `tracking_started`, saved once with it on a fresh install:
   records from earlier builds, whose tracking was best effort, never purge.
2. **Freeze.** Sign-out ends the session identity and freezes `FirestoreWriteGate` (#542). Every
   queued write (`set`, `delete`, batches) is handed to the SDK inside `enqueue`, under the same
   lock as `freeze()`. The SDK queues the write and `waitForPendingWrites` on one serial worker,
   so a write handed off before the freeze is counted by the check, and a later one is refused
   with UNAUTHENTICATED. Transactions are not queued offline and need no gate.
3. **Check.** `waitForPendingWrites`, bounded at 2 s, while still signed in. Then auth sign-out.
4. **Purge.** Only if the check passed, the account's removal from the record reached the disk,
   the record is now empty and known, and no record write failed in this process:
   `terminate()` then `clearPersistence()`. The next session waits behind the progress
   indicator until both finish. Termination unregisters the SDK instance, so its replacement
   receives the previous Firestore settings before admission resumes (#755). This preserves a
   configured endpoint/cache policy even if persistence clearing fails; no cached data is restored.

Otherwise the cache and its queued writes stay, and the reason is logged. An updated install,
whose history before #464 is unknown, never purges. `destructivePurgeEnabled = false` is a test
seam that keeps the cache.

Limits: a sign-out triggered outside the app (for example a revoked token) does not purge; an
account that never signs back in keeps purging disabled on that device; a device whose storage
rejects every write cannot start a session until it accepts one.

### Tests

The purger tests cover each step and failure above with virtual time. The two-account emulator
regression uses each actual Firebase UID: Bob's sign-out does not purge while Alice's offline
write is queued; once Alice is back and her write reached the server, the purge succeeds.
