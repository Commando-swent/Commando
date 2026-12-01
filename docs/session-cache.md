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
  device. Do not read private data from it without checking its owner against the session: the
  cache is only purged on sign-out when it is safe (see below).
- Showing cached data never proves it is current; always mark it as stale with `confirmedAt`.

## Trip details reads

<!-- AI assistance: OpenAI Codex (#391 / #392). -->

`TripRepository.getTripById` requires a server read and rejects snapshots containing pending
local writes. An offline SDK cache hit therefore returns `TripError.NetworkError`, not success
or `NotFound`. A successful read can populate the account-scoped session cache after the caller
checks its session. Retrying after reconnection must confirm the trip again before enabling live
actions or updating the confirmation time.

Future offline consumers may retain previously confirmed data on `NetworkError` (including an
unconfirmed pending-write snapshot) or `Unknown`, visibly stale and with its original timestamp.
`NotFound`, `PermissionDenied` and `InvalidData` must invalidate that trip's entry. Cancellation
propagates to the caller. This change does not implement screen caching. By-ID publication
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

<!-- AI assistance: Claude Code (#464). -->

In-app sign-out goes through the process-wide `FirestoreCachePurger.shared` that `MainActivity`
passes to `CommandoApp` and uses for its photo guard (tests without one never purge), in an activity-scoped ViewModel that ignores a second
tap while one runs and disables the sign-out button:

1. Writes stop first: the session identity ends (`SessionOrderViewModel.signingOut`), so every
   session repository refuses to write, and `ProfilePhotoRepositoryFirestore`, kept across
   accounts, refuses to enqueue while `writesFrozen` is true. A failed sign-out restores both.
2. While the account is still signed in, `waitForPendingWrites()` runs for at most
   `CHECK_TIMEOUT_MS` (2 s). Firestore keeps pending writes per user, so this check cannot run after
   sign-out.
3. Auth signs out (and the session cache is closed). If it fails, nothing else happens. A sign-out
   cancelled during the check (the activity finishes) still signs out, without purging.
4. Each account is recorded in private preferences (synchronous `commit()`) when its session
   starts, before it writes, and removed only once its check passed and it signed out. The cache is
   cleared only when that record exists and is then empty, so another account's queued writes
   survive a later sign-out, a process death or an external sign-out. Only a fresh install starts
   an empty record; an updated install (possibly with untracked writes) never purges. A failed
   commit also skips the purge. Every skip is logged.
5. Otherwise the instance is terminated and its persistence cleared. These local steps are not
   timed out: the next account waits, behind a progress indicator, until they end.

Limit: one in-flight write that a session repository admitted before step 1 (it checked the
session just before the freeze) can still be enqueued during the check and be cleared. Tracking
each repository's writes is left to a follow-up issue.

A purge failure is logged and never fails the sign-out. After `terminate()`,
`FirebaseFirestore.getInstance()` returns a new instance: session repositories are rebuilt for the
next account, and `CommandoApp` creates them only once `purging` is false, so they never get the
terminated one. A repository kept across accounts must resolve the instance on each call, as
`ProfilePhotoRepositoryFirestore` does. A sign-out from outside the app (token revoked, account
deleted elsewhere) does not purge, and its account stays recorded.

