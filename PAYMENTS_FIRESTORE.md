# Simulated payment and refund persistence

The shared repository processes simulated payments and refunds without accepting
amounts, identities or credentials from the caller. No real money is transferred.

## Documents

- `payments/{orderId}`: `orderId`, `requesterId`, integer `amountCents`, `method`
  (`TWINT`/`CARD`), `status` (`PENDING`/`CONFIRMED`/`FAILED`/`UNCERTAIN`).
  Captured products plus commission stay immutable; the payment ID is the order ID.
- `refunds/{orderId}`: `operationId` (`refund-{orderId}`), `orderId`, `paymentId`
  (order ID), `requesterId`, `requestedBy`, integer `amountCents`, `status` and
  server `updatedAt`. Refunds use the same four outcomes.

Participants can get these documents; listing/deletion is denied. Only the
authenticated requester can create a payment for an ACCEPTED order. The transaction
derives its amount from the persisted items and commission. The simulation settles
synchronously, so clients may only write `CONFIRMED` or `FAILED`. Confirmed payments are
read-only; a failed payment may retry the same order-based ID and change its simulated
method. `PENDING` and `UNCERTAIN` are reserved for a future trusted server or provider
callback, which must also reconcile them; the client returns such records unchanged and
never reprocesses them. No client-created record can block handoff, cancellation or retry.

## Lifecycle and rollout

Only a legacy pending requester or an accepted-order owner can initiate a refund.
Payment and refund transactions derive identity/amount from order, trip, payment and
refund reads. Retries keep the operation; confirmed refunds are read-only. PENDING,
FAILED and UNCERTAIN refunds cannot authorize terminal cancellation. Rules use saved
refunds to block forward transitions; captured pending orders cannot be edited or
rejected.
A recorded payment must be CONFIRMED before READY_FOR_HANDOFF. Legacy orders with
no payment remain compatible; globally requiring a payment belongs to #420.
The existing order repository owns cancellation and its event (#403/#404).
Client CONFIRMED writes are simulation-only. Before #407 or a real provider,
confirmation must move to a trusted server and client confirmation writes be denied.

Coordinate/deploy production rules before #407. Simulation callbacks must remain
pure because transactions retry; no real provider is called. Emulator validation
does not establish deployed-backend behavior. Bind identity to one permanent session.

## Offline contract (#426 / #407)

All payment/refund operations require server transactions: cached records cannot
satisfy offline reads, and refunds are not queued. A transport failure returns
`PaymentError.UNKNOWN`, never a missing record or confirmed refund. Keep the order
unchanged, show retry feedback, and reconcile persisted state after reconnection
before retrying the same operation; a lost response may follow a server commit.

## Order Details refund integration (#407)

Order Details reuses its payment read, then reads the refund separately. Paid cancellation
waits for CONFIRMED; PENDING/UNCERTAIN only allow status reconciliation. A failed refund may
retry the same operation. Session changes discard private feedback; offline copies hide it.
`supportsRefundRequests` defaults to false: the current client-simulated Firestore adapter
cannot initiate refunds from this flow. A trusted backend from #505 must explicitly enable
commands before paid cancellation is activated. Existing confirmed refunds remain readable.

## Trusted Stripe refunds (#505)

AI assistance: OpenAI Codex for this section and the refund implementation/tests.

The shared Stripe backend exposes `startStripeRefund({orderId})` and
`getStripeRefundStatus({orderId})` in `europe-west6`. Both require the existing verified
EPFL session. Extra fields (including amounts/statuses) are rejected. Only the pending
requester or accepted-order Commando can start/retry; either participant can reconcile.
The full amount comes from the captured Stripe payment. These calls return `{status}`
using the four existing refund outcomes; status is null if no Stripe operation exists.
Legacy simulated records remain the responsibility of the existing repository.

Public `refunds/{orderId}` keeps the existing eight-field schema and stable
`refund-{orderId}` identity. Server-only `stripeRefunds/{orderId}` binds a private
attempt to the captured payment operation/intent, amount and provider refund ID.
The transaction reserves the public refund before contacting Stripe, so existing
rules reject a competing handoff. If handoff wins first, reservation is ineligible.
Provider calls run outside retryable transactions. This backend never changes an
order, publishes cancellation events or cancels a trip.

Lost replies become UNCERTAIN. Reconciliation retrieves a known refund or resumes
the same idempotent attempt within 23 hours. After that window it searches Stripe
refunds for the captured intent and attempt metadata, without issuing another refund.
An absent lookup remains UNCERTAIN and needs operator investigation; it does not
prove no refund happened. Only a verified definitive failure permits a new private
attempt. Delayed events from earlier attempts are ignored; CONFIRMED never regresses.
The existing signed webhook also accepts refund.created/updated/failed, checking
capture identity, amount and currency before updating the public record.

Callable errors preserve Firebase codes: unauthenticated, permission-denied,
not-found, invalid-argument, data-loss and unavailable. A failed-precondition includes
`details.reason` NOT_CAPTURED or INELIGIBLE. Android maps these to PaymentError;
transport failures must keep cancellation blocked until a successful reconciliation.

Rollout: deploy the backend and matching rules before enabling Android commands.
Stripe-backed payment/refund client writes remain denied. Sandbox keys are required;
no live settlement or deployment is included here. Local Auth/Firestore/Functions
tests use a fake provider and signed webhook fixtures. They do not establish a real
Stripe sandbox refund or deployed-project behavior; replay with the team's sandbox
configuration before closing that validation task.

## Android provider recovery (#506 / #507)

AI assistance: OpenAI Codex for this integration and its tests.

`StripeRefundPaymentRepository` decorates the existing session-bound repository.
Order Details keeps its single payment/refund section, controller and cancellation
operations. A refund read calls getStripeRefundStatus before reading the authorized
server document; a start calls startStripeRefund and reads that same document.
No amount, caller identity or local confirmation is sent. Malformed replies, a missing
record after a reported refund and account changes fail closed. Callable errors map
to the existing PaymentError values, and coroutine cancellation propagates.

Pending/uncertain refunds offer reconciliation, and failed attempts use the existing
retry action. Reconnect, navigation return and ViewModel retention reuse the current
refresh/session handling. Deploy #505's backend/rules before releasing this binding;
an unavailable endpoint blocks paid cancellation without fabricating a refund.

Trip cancellation retains its open-order guard: resolve each eligible order through
Order Details, then cancel the trip once all affected orders are terminal. A partial
refund does not cancel the trip or repeat already completed per-order operations.
There is no new aggregate cancellation policy or dashboard. Local integration tests
cover this sequence and lost-reply recovery; the configured real sandbox Android
journey and device rotation remain to be replayed with the team setup.
