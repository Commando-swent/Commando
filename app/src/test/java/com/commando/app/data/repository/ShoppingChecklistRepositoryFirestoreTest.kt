package com.commando.app.data.repository

// AI assistance: Claude Code. #593 decoding, callable payload and failure mapping regressions;
// confirmed skips (#655).
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.ShoppingChecklistRepositoryFirestore
import com.commando.app.model.Order
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.ShoppingChecklistItem
import com.commando.app.model.ShoppingChecklistLine
import com.commando.app.model.ShoppingChecklistSkip
import com.google.android.gms.tasks.Tasks
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import com.google.firebase.functions.FirebaseFunctionsException.Code
import com.google.firebase.functions.HttpsCallableResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ShoppingChecklistRepositoryFirestoreTest {
  private val now = Instant.parse("2026-12-08T12:00:00Z")
  private val trip = "trip"
  private val milk = OrderItem("migros:milk", "Milk", 150, 2)
  private val bread = OrderItem("migros:bread", "Bread", 300, 1)
  private var user: String? = "owner"
  private val firestore = mockk<FirebaseFirestore>()
  private val functions = mockk<FirebaseFunctions>()
  private val payload = slot<Any>()
  private val invalid = RepositoryResult.Error(OrderError.InvalidData)

  private fun repository() =
      ShoppingChecklistRepositoryFirestore(
          { user },
          firestore,
          functions,
          Clock.fixed(now, ZoneOffset.UTC),
      )

  private fun order(
      id: String,
      vararg items: OrderItem,
      status: OrderStatus = OrderStatus.ACCEPTED,
  ) = Order(id, trip, "requester-$id", items.toList(), 50, status, now)

  private fun snapshot(id: String, data: Map<String, Any?>?): DocumentSnapshot =
      mockk(relaxed = true) {
        every { this@mockk.id } returns id
        every { this@mockk.data } returns data
        every { exists() } returns (data != null)
        every { getString(any()) } answers { data?.get(firstArg<String>()) as? String }
        every { this@mockk.get(any<String>()) } answers { data?.get(firstArg<String>()) }
      }

  private fun query(vararg documents: DocumentSnapshot): QuerySnapshot = mockk {
    every { this@mockk.documents } returns documents.toList()
  }

  private fun stubDocument(collection: String, id: String, data: Map<String, Any?>?) {
    every { firestore.collection(collection).document(id).get(Source.SERVER) } returns
        Tasks.forResult(snapshot(id, data))
  }

  private fun stubPaidOrder(
      order: Order,
      provider: String? = "stripe",
      status: String = "CONFIRMED",
      settlement: Map<String, Any?>? = null,
      proposals: List<DocumentSnapshot> = emptyList(),
      skipped: List<DocumentSnapshot> = emptyList(),
  ) {
    stubDocument(
        "payments",
        order.id,
        mapOf(
            "orderId" to order.id,
            "requesterId" to order.requesterId,
            "amountCents" to 650L,
            "method" to "CARD",
            "status" to status,
            "provider" to provider,
        ),
    )
    stubDocument("orderSettlements", order.id, settlement)
    every {
      firestore
          .collection("orders")
          .document(order.id)
          .collection("replacementProposals")
          .get(Source.SERVER)
    } returns Tasks.forResult(query(*proposals.toTypedArray()))
    every {
      firestore
          .collection("orders")
          .document(order.id)
          .collection("skippedItems")
          .get(Source.SERVER)
    } returns Tasks.forResult(query(*skipped.toTypedArray()))
  }

  private fun groups() =
      firestore.collection("shoppingChecklists").document(trip).collection("lineGroups")

  private fun stubGroups(vararg groups: DocumentSnapshot) {
    every { groups().get(Source.SERVER) } returns Tasks.forResult(query(*groups))
  }

  private fun line(
      orderId: String,
      productId: String,
      purchased: Boolean,
      version: Any?,
      updatedAt: Any? = null,
  ) =
      "$orderId/$productId" to
          mapOf(
              "orderId" to orderId,
              "purchased" to purchased,
              "version" to version,
              "updatedAt" to updatedAt,
          )

  private fun group(productId: String, lines: Any?) =
      snapshot(productId, mapOf("productId" to productId, "lines" to lines))

  @Test
  fun getChecklistDecodesOnlyValidProgressAndProviderConfirmedOrders() = runTest {
    val paid = order("a", milk, bread)
    val simulated = order("b", milk)
    val unpaid = order("c", milk)
    stubPaidOrder(
        paid,
        settlement =
            mapOf(
                "status" to "CONFIRMED",
                "orderId" to "a",
                "requesterId" to "requester-a",
                "termsRevision" to 0L,
                "capturedCents" to 650L,
                "finalAmountCents" to 600L,
                "refundedCents" to 50L,
            ),
        proposals =
            listOf(
                snapshot(
                    "proposal",
                    mapOf(
                        "productId" to "migros:bread",
                        "name" to "Rye bread",
                        "unitPriceCents" to 280L,
                        "response" to "ACCEPTED",
                        "proposedAt" to Timestamp(now),
                        "respondedAt" to Timestamp(now),
                    ),
                ),
            ),
    )
    stubPaidOrder(simulated, provider = null)
    stubDocument("payments", "c", null)
    val failed = order("f", milk)
    stubPaidOrder(failed, status = "FAILED")
    val unsettled = order("g", milk)
    stubPaidOrder(unsettled)
    stubGroups(
        group(
            "migros:milk",
            mapOf(
                line("a", "migros:milk", true, 3L, Timestamp(now)),
                "x" to emptyMap<String, Any>(),
                "notAMap" to "value",
                "z" to mapOf("orderId" to "z", "version" to 1L),
                line("y", "migros:milk", true, "1"),
                line("w", "migros:milk", true, 0L),
                "v" to mapOf("orderId" to "v", "purchased" to true),
            ),
        ),
        group("migros:bread", "notAMap"),
        snapshot("missing", mapOf("lines" to emptyMap<String, Any>())),
    )

    val result =
        repository()
            .getChecklist(
                trip,
                listOf(
                    paid,
                    simulated,
                    unpaid,
                    failed,
                    unsettled,
                    order("d", milk, status = OrderStatus.PENDING),
                    order("h", milk).copy(tripId = "other"),
                ),
            )

    val checklist = (result as RepositoryResult.Success).data
    assertEquals(listOf("Milk", "Rye bread"), checklist.items.map { it.name }.sorted())
    val milkRow = checklist.items.single { it.productId == "migros:milk" }
    assertEquals(
        listOf(ShoppingChecklistLine("a", 2, true, 3, now), ShoppingChecklistLine("g", 2)),
        milkRow.lines,
    )
    assertEquals(2L, milkRow.purchasedQuantity)
    assertEquals(4L, milkRow.requiredQuantity)
    assertEquals(280, checklist.items.single { it.productId == "migros:bread" }.unitPriceCents)
    assertEquals(1_250L, checklist.totalAmountCents)
  }

  @Test
  fun malformedPaymentIsInvalidData() = runTest {
    stubGroups()
    stubDocument("payments", "a", mapOf("orderId" to "a"))
    assertEquals(invalid, repository().getChecklist(trip, listOf(order("a", milk))))
  }

  @Test
  fun malformedReplacementIsInvalidData() = runTest {
    stubGroups()
    val paid = order("a", milk)
    stubPaidOrder(
        paid,
        proposals = listOf(snapshot("malformed", mapOf("productId" to "migros:milk"))),
    )
    assertEquals(invalid, repository().getChecklist(trip, listOf(paid)))
  }

  @Test
  fun confirmedSkipIsReadAndAMalformedOneIsInvalidData() = runTest {
    stubGroups()
    val paid = order("a", milk)
    stubPaidOrder(
        paid,
        skipped = listOf(snapshot("key", mapOf("productId" to "migros:milk", "skippedAt" to null))),
    )
    val row = (repository().getChecklist(trip, listOf(paid)) as RepositoryResult.Success).data.items
    assertEquals(listOf(ShoppingChecklistSkip("a", 2)), row.single().skipped)
    stubPaidOrder(paid, skipped = listOf(snapshot("malformed", mapOf("skippedAt" to null))))
    assertEquals(invalid, repository().getChecklist(trip, listOf(paid)))
  }

  @Test
  fun firestoreFailureIsMappedAndOfflineIsANetworkError() = runTest {
    for ((code, error) in
        listOf(
            FirebaseFirestoreException.Code.PERMISSION_DENIED to OrderError.PermissionDenied,
            // Offline, so the ViewModel shows the saved copy (#621).
            FirebaseFirestoreException.Code.UNAVAILABLE to OrderError.NetworkError,
        )) {
      every { groups().get(Source.SERVER) } returns
          Tasks.forException(FirebaseFirestoreException("failed", code))
      assertEquals(RepositoryResult.Error(error), repository().getChecklist(trip, emptyList()))
    }
  }

  @Test
  fun signedOutOrInvalidTripNeverTouchesFirestore() = runTest {
    assertEquals(invalid, repository().getChecklist("a/b", emptyList()))
    user = null
    val signedOut = RepositoryResult.Error(OrderError.NotAuthenticated)
    assertEquals(signedOut, repository().getChecklist(trip, emptyList()))
    assertEquals(signedOut, save())
    verify(exactly = 0) { firestore.collection(any()) }
    verify(exactly = 0) { functions.getHttpsCallable(any()) }
  }

  private fun item(
      vararg lines: ShoppingChecklistLine =
          arrayOf(ShoppingChecklistLine("a", 2, false, 1), ShoppingChecklistLine("b", 1))
  ) = ShoppingChecklistItem("key", "migros", "migros:milk", "Milk", 150, 3, 0, lines.toList())

  private suspend fun save() = repository().setPurchased(trip, item(), true, "operation")

  private fun respond(data: Any?) {
    every {
      functions.getHttpsCallable("setShoppingChecklistPurchased").call(capture(payload))
    } returns Tasks.forResult(mockk<HttpsCallableResult> { every { getData() } returns data })
  }

  private fun fail(code: Code, cause: Throwable? = null) {
    // The SDK's constructors are internal; the one taking a cause requires it to be non-null.
    val arguments = listOf("fixture", code, null) + listOfNotNull(cause)
    val constructor =
        FirebaseFunctionsException::class.java.declaredConstructors.single {
          it.parameterCount == arguments.size &&
              (cause == null || it.parameterTypes.last() == Throwable::class.java)
        }
    constructor.isAccessible = true
    val failure = constructor.newInstance(*arguments.toTypedArray()) as FirebaseFunctionsException
    every { functions.getHttpsCallable("setShoppingChecklistPurchased").call(any()) } returns
        Tasks.forException(failure)
  }

  @Test
  fun setPurchasedSendsTheExactIntentAndMapsVersionsByOrder() = runTest {
    respond(mapOf("resultVersions" to mapOf("a" to 2, "b" to 1L)))

    assertEquals(RepositoryResult.Success(mapOf("a" to 2L, "b" to 1L)), save())
    assertEquals(
        mapOf(
            "tripId" to trip,
            "productId" to "migros:milk",
            "purchased" to true,
            "operationId" to "operation",
            "lines" to
                listOf(
                    mapOf("orderId" to "a", "expectedVersion" to 1L),
                    mapOf("orderId" to "b", "expectedVersion" to 0L),
                ),
        ),
        payload.captured,
    )
  }

  @Test
  fun malformedCallableResponsesAreInvalidData() = runTest {
    for (response in
        listOf(
            null,
            mapOf("other" to 1),
            mapOf("resultVersions" to mapOf("a" to "1", "b" to 1L)),
            mapOf("resultVersions" to mapOf("a" to 2L)),
        )) {
      respond(response)
      assertEquals(invalid, save())
    }
  }

  @Test
  fun callableFailuresAreMapped() = runTest {
    for ((code, error) in
        listOf(
            Code.UNAUTHENTICATED to OrderError.NotAuthenticated,
            Code.PERMISSION_DENIED to OrderError.PermissionDenied,
            Code.INVALID_ARGUMENT to OrderError.InvalidData,
            Code.FAILED_PRECONDITION to OrderError.InvalidData,
            Code.ABORTED to OrderError.Unknown,
            Code.INTERNAL to OrderError.Unknown,
            // Offline, so the ViewModel keeps the tick pending (#621).
            Code.UNAVAILABLE to OrderError.NetworkError,
            Code.DEADLINE_EXCEEDED to OrderError.NetworkError,
        )) {
      fail(code)
      assertEquals(RepositoryResult.Error(error), save())
    }
    // A lost connection surfaces as INTERNAL wrapping the IOException.
    fail(Code.INTERNAL, IOException("offline"))
    assertEquals(RepositoryResult.Error(OrderError.NetworkError), save())
  }

  @Test
  fun aResultForAnEndedSessionIsDiscarded() = runTest {
    every { functions.getHttpsCallable("setShoppingChecklistPurchased").call(any()) } answers
        {
          user = "other"
          Tasks.forResult(mockk<HttpsCallableResult> { every { getData() } returns null })
        }
    assertEquals(RepositoryResult.Error(OrderError.NotAuthenticated), save())
  }
}
