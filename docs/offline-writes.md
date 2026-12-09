# Safe writes across connection loss

<!-- AI assistance: Claude Code drafted this page (#394) and the checklist section (#621). -->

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
| Order creation | `ReviewOrderViewModel` (order session saved state, same account and trip only) | `FirebaseOrderFirestoreDataSource.create` (transaction) |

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
- An order intent is kept per trip in the order session's saved state: leaving Review and process
  death keep it; sign-out, a swipe-away, force stop or reboot drop it (#620).
- An uncertain order locks the basket: the only action is Retry, which resends the same ID and data.
  Send is disabled offline and nothing is sent on reconnection (#620).
- Profile photo and position writes can still be queued offline.
- Order creation reads the trip owner before its transaction, so the trip is not a precondition and
  concurrent orders on one trip do not abort each other over it.
