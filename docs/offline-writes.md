# Safe writes across connection loss

<!-- AI assistance: Claude Code drafted this page (#394), the checklist section (#621) and the position and account sections (#622). -->

Command'o must not queue writes offline. Chat messages and trip publication follow these rules;
other writes do not yet (see Limits).

## Firestore SDK facts

- Offline persistence is on by default. An offline `set()`, `update()` or batch is queued and sent
  on reconnection; its task waits for the server with no timeout.
- A transaction is never queued. Offline it fails with `UNAVAILABLE` (about 10 s in the emulator
  test). `disableNetwork()` does not block transactions, so tests cannot use it for this.
- Cancelling the awaiting coroutine does not cancel the write: "the UI stopped waiting" never means
  "the write failed".

## Rules

1. **Create in a transaction**: write only if the document is absent; never overwrite one.
2. **One ID per intent**, created once and reused by every retry. While the outcome is uncertain,
   keep the exact data with the ID, lock editing and resend that data. Only a confirmed or
   definitively refused write releases the ID.
3. **Check before confirming**: an existing document is a success only if it belongs to the
   session's user and matches the intent; otherwise return a definitive error. A document whose
   legitimate later changes alter its data (an order already edited or no longer pending, with the
   same requester and trip) still resolves its intent, since the ID was generated on the device.
4. **Uncertain is not failed**: network, unknown, timeout and cancellation may follow a commit.
   Never say nothing was created. Validation and permission errors are definitive.
5. **Rules are the last guard**: they must forbid changing an existing document's fields.

## Where it is used

| Write | Intent kept by | Write once in |
|---|---|---|
| Chat message | `OrderChatViewModel` (saved state) | `OrderChatRepositoryFirestore.writeOnce` |
| Trip publication | `CreateTripViewModel` (saved state, same account only) | `FirebaseTripFirestoreDataSource.createTripIfAbsent` |
| Order creation | `ReviewOrderViewModel` (order session saved state and private device store, same account and trip only) | `FirebaseOrderFirestoreDataSource.create` (transaction) |

## Shopping checklist (#621)

- A tick is one call to the `setShoppingChecklistPurchased` callable (#593), so it is never queued;
  offline it fails with `NetworkError`.
- Offline, the screen shows the account's last confirmed list with its time. A tick made offline,
  or failing on the network, is kept as pending in the session cache with its operation ID and
  shown as "Syncing": leaving the screen keeps it; sign-out or process death drops it.
- The next load (reconnection, resume or retry) reads the server after any earlier load, then sends
  each pending change once if its row is unchanged, versions included; a network failure puts it
  back. A save that landed unseen is seen as already done and not resent; one that commits only
  after the load read the row is resent with its operation ID and replays its receipt. If the
  row changed (another tick, or a newly paid order line) or is gone, the server wins and a note
  says the changes were not saved.

## Limits

- Leaving the trip form drops its pending intent; process death keeps it (#429).
- An order intent is kept per trip in the order session's saved state and, written synchronously
  before the first attempt, in private per-account preferences (`orderIntents`). Leaving Review,
  process death, a swipe-away, force stop and reboot keep it; the next session of the same account
  restores it, keeps the basket locked and reconciles it by ID on Retry (#620, #728). If that write
  fails, nothing is sent and the next attempt keeps the same ID. The device store is the record: an
  older saved-state snapshot never overrides it nor brings back a cleared intent. A completed
  sign-out drops it; another account never reads it. The basket itself still lives in saved state
  only, so force stop or reboot lose an unsent basket that has no intent yet.
- An uncertain order locks the basket: the only action is Retry, which resends the same ID and data.
  Send is disabled offline and nothing is sent on reconnection (#620).
- Profile photo writes can still be queued offline, as can the two position writes below that are
  queued on purpose.
- Order creation reads the trip owner before its transaction, so the trip is not a precondition and
  concurrent orders on one trip do not abort each other over it.

## Position writes (#463, #622)

- **Publishing** is a transaction (position and discovery consent together), so it is never
  queued. Offline it fails with `PositionUnavailableException`: the cycle is skipped and the next
  cycle publishes a fresh fix, never the old one.
- **Resuming after a connection loss.** Each 10 s cycle first reads the owner's trips from the
  server (`getMyTrips`, session-bound, never the cache). A network error skips the cycle without
  publishing. The first successful read decides: a trip that ended, was cancelled or departed
  stops sharing and deletes the position, even if the owner has another upcoming trip: after a
  loss (a failed read or an offline publication), sharing never moves to another trip until the
  owner starts it again. The trip last published keeps the share on every later cycle while it
  stays eligible, even if another trip now departs earlier. A sign-out,
  an account switch or a manual stop during that read discards its late result, and reconnecting
  never restarts a stopped share. The rules still refuse a publication whose trip became
  ineligible between the read and the write. `ConnectivityMonitor` plays no part in this.
- **Queued on purpose:** `stopSharing` stays a batch so a stop never waits for the network. Until
  the delete reaches the server, the last fix stays readable there by requesters the rules allow;
  clients hide fixes older than 2 min. A publication already in flight when the stop starts can
  also commit after the delete. The requester's `viewers/{uid}` pointer holds no coordinates and
  the rules recheck its order on every read.

## Account switch while offline (#622)

- Firestore keeps queued writes per signed-in account. A write queued by account A, such as a
  position stop, stays on the device while account B is signed in, is never sent with B's
  credentials, and is sent once A signs in again. Signing out does not cancel it.
- Offline, the sign-out check finds that write, so the disk cache is not purged
  ([session-cache.md](session-cache.md)). A's documents stay on disk, but B never reads them:
  repositories read from the server and are bound to the session. Anyone with access to the app's
  storage still could.
- The session cache, the basket and the order IDs awaiting an outcome belong to one account: B
  starts with an empty cache and never gets A's basket or pending order back.
- `AccountSwitchOfflineJourneyEmulatorTest` checks this journey on the emulators: A's trip is on
  the shared disk cache, B's repositories return no data offline and are refused
  A's checklist and position online, and A's queued stop reaches the server only after A signs in
  again.
