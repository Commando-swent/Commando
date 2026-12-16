# Selected-order live positions (#259 / #269)

AI assistance: OpenAI Codex (implementation, tests and documentation).

## Contract

`CommandoPositionRepository` replaces/deletes the authenticated owner's one position.
The document contains `tripId`, latitude, longitude, accuracy, UTC capture time and a server
update timestamp. No location history is stored. Publication requires an owned IN_PROGRESS
trip or a PUBLISHED trip with a future departure. Invalid, future, stale and regressing
capture timestamps are rejected; equal capture timestamps are allowed.

`observe(ownerId, orderId?)` is cold and cancellable. A requester supplies an active order ID;
only the owner can read without an order witness. Authenticated strangers cannot read a
position even while the trip is published, and collection scans are denied. Discovery is
outside the current sprint scope.

The private `commandoPositions/{ownerUid}/viewers/{requesterUid}` pointer stores one order ID.
It is a lookup witness, not an ACL: rules recheck the persisted requester, active status
(PENDING/ACCEPTED/READY_FOR_HANDOFF), trip owner and exact equality between the order's
trip ID and the published position's trip ID on every position read. An order on another
trip of the same commando grants no access. Missing positions are readable only by the owner
or an authenticated requester with a valid active-order witness, preventing an existence oracle.
Terminal orders
revoke access. The repository also watches the order, so a quiet stream closes on revocation.
Pointers contain no coordinates and are readable/deletable only by their requester.

Only server-confirmed positions are exposed. Null means absent/unconfirmed/malformed/expired;
exceptions mean authorization or transport failure. Quiet snapshots expire after 120 seconds.
Order confirmation and position updates are combined independently: confirming a pending order
restores the previous fix only if its original capture time is still fresh. Cancellation or
logout removes position, order and Auth listeners. Fake storage models transport and freshness,
not authorization; its observable identity terminates quiet streams on logout/account change.

## Integration and verification

This backend does not activate GPS collection or render markers. Integration must reuse the
existing provider/map, require explicit foreground opt-in, preserve the original monotonic fix
age when converting to UTC, cancel late results and display sharing/cleanup failures.
Await deletion before normal sign-out while still authenticated. Offline deletion or forced
external logout cannot guarantee immediate remote erasure; reader expiry is the fallback.

Run `./gradlew ktfmtCheck check assembleDebug` and the Firebase emulator security suite.
Versioned rules are not deployed automatically. Emulator/injected coordinates do not establish
production-rule deployment or physical-device location acquisition.

## Foreground and selected-order integration (#292)

Sharing controls are hosted by the authenticated app, so navigating away from Home does not
stop foreground sharing. Backgrounding, role exit and root disposal start ViewModel-owned
shutdown; rotation retains consent. Normal sign-out awaits cleanup and failed deletion remains
retryable. Returning from background requires a new explicit opt-in.

The publisher checks owned trips each cycle and prioritizes IN_PROGRESS over future PUBLISHED.
Foreground Android location callbacks can publish the first fresh fix immediately. The subscription
requests fixes every second. During steady sharing, publications are at least three seconds apart,
measured from the last successful write on Android’s monotonic clock. Fixes within that window
are coalesced to the latest pending fix before the eligibility read. An explicit audience change
replaces the former publication immediately. A provider with no first fix waits for a callback. An
unavailable provider reports a location error.
A 10-second fallback still checks eligibility and requests a fix when the source is quiet.
A network failure (trip fetch or position write) skips that cycle and the next one
retries; any other fetch failure stops sharing until explicit retry, rather than treating cached
or unknown eligibility as authorization. Rules independently reject ineligible publication.

Order Details exposes tracking only to the selected active order's requester. The shortcut
opens the same map as the navigation bar, selects My Orders and focuses the selected commando
on the first available fix. Recentering preserves the zoom level. Leaving or backgrounding
clears coordinates and cancels the observation. Viewing an authorized shared position requires
no location permission from the requester.

The sharing components are #271 / #274; this PR wires them into the application.

The S6 work in #270/#272 (temporarily closed) retains automatic discovery, automatic mode
switching, multi-commando grouping and summaries. #273/#275 are closed; this implementation
does not depend on them. Deployed rules, actual physical acquisition, Figma alignment and a
production two-user demonstration remain checks to perform separately from injected tests.

## Reactive discovery and tracking (#270 / #364)

`observeUpcomingTrips` and `observeMyOrders` are session-bound streams; null means
unconfirmed metadata, never a confirmed empty list. Cached/pending snapshots cannot
select discovery. #270 supplies the repository feeds and discovery authorization; #369 supplies
the ViewModel mode selection and grouping. #272 supplies foreground wiring, controls and navigation.
The repository/security PR closes #270; the separate ViewModel PR closes #369.
Upcoming-trip feeds also expire departures using the repository clock, even when no
Firestore snapshot changes; unconfirmed or replacement snapshots cancel the old timer.

`LiveMapViewModel.start/stop` own listener lifetimes. Tracking retains closed-trip orders
and every order link. The map initially shows My Orders when there is an active order and
Nearby when there are no active orders. Users can switch modes on the map. Nearby shows
upcoming published trips with available capacity and applies the shared trip filters. It
uses a permitted live fix when nearby, or the published handoff when that is nearby and a
live fix is unavailable. A local clock expires fixes without backend events. Session changes and retry cancel the former observers and reject late
results. The ViewModel tries each distinct associated-trip witness without widening S5 access.

Discovery uses **separate consent on every publication**: `publishForDiscovery` writes
the existing single position and `commandoPositions/{uid}/discovery/consent` atomically.
The latter contains `enabled`/`tripId` and a server `updatedAt` revision, readable by
authenticated users. Each publication advances that revision so rapid opt-out/opt-in
can restart a permission-revoked listener even if intermediate snapshots coalesce. A healthy
listener stays attached across renewals for the same trip. Coordinate
reads require enabled consent for the exact shared trip, still PUBLISHED and future.
Ordinary `publish` atomically disables discovery; stopping deletes both documents.
Rules require both position and consent to carry the same owned trip and the current
server write time, rejecting standalone publication or consent writes.
Collection scans remain denied. Nearby means the shared 500 m radius from the selected
delivery point, or EPFL centre when absent; shared store/time/handoff filters also apply.
This is a presentation filter, not a geographic access restriction. Rules remain local
until reviewed and deployed; no deployment or two-user production demo is claimed.
