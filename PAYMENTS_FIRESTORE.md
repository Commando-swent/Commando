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

## Stripe Connect sandbox (#484)

Stripe Connect is the provider for the S8 sandbox. The platform creates a CHF
PaymentIntent and binds the accepted order to the verified Swiss connected
account of its trip owner. The funds flow uses separate charges and transfers.
The S8 charge is on the platform test account. The backend records the intended
beneficiary and transfer group for the S9 transfer and bank payout.

The backend calculates the amount from the persisted accepted order items and
commission in integer cents. If the negotiation work changes how its accepted
revision is materialized, #487 and #484 must keep this calculation and the
Firestore handoff rule aligned before exposing checkout.

The existing `payments/{orderId}` document provides participant-only status.
A Stripe reservation sets that record to `PENDING` before calling the provider.
Stripe-owned records carry `provider: "stripe"` and cannot be overwritten by
the simulated client. They also reject simulated refund writes. The old
payment/refund paths support existing simulated orders during development.
Use trusted confirmation for provider checkout and remove the simulated write
path before making provider payments mandatory.

Private `stripePayments/{orderId}` and `stripeBeneficiaries/{uid}` documents
hold stable operation IDs and Stripe references. Firebase clients cannot read or
write them. Stripe calls run outside Firestore transactions and use the
persisted operation ID as their idempotency key. After an unresolved create
passes the replay window, the operation requires reconciliation rather than a
new Stripe charge. The app resets private checkout or onboarding state on
session changes.

A signed event or authenticated server retrieval can reconcile an intent only
when it matches the reserved currency, amount, method, beneficiary and operation.
`CONFIRMED` requires the full CHF amount to have been received. A declined attempt
keeps the same intent retryable and a canceled intent becomes `FAILED`. Retrying an accepted order starts a new
Stripe attempt after rechecking the order and beneficiary. Events for the canceled
attempt cannot change its replacement.
The stored payment reaches a terminal state once. While an intent can still be
paid, keep the order payable and require the same intent on retry.

See [the payment backend setup](functions/README.md) for the callable contract,
local test commands and live activation requirements.
