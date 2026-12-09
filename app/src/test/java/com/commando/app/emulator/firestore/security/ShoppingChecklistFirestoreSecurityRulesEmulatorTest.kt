package com.commando.app.emulator.firestore.security

// AI assistance: Claude Code.
import com.commando.app.data.repository.OrderError
import com.commando.app.data.repository.OrderResult
import com.commando.app.data.repository.ShoppingChecklistRepositoryFirestore
import com.commando.app.data.repository.documentKey
import com.commando.app.model.Order
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.ShoppingChecklistItem
import com.commando.app.model.buildShoppingChecklist
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Source
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Repository and direct SDK access to checklist progress against the production rules. */
@RunWith(RobolectricTestRunner::class)
class ShoppingChecklistFirestoreSecurityRulesEmulatorTest {
  private val milk = ShoppingChecklistItem("milk", "Milk", 3, purchased = false)
  private val bread = ShoppingChecklistItem("bread", "Bread", 1, purchased = false)

  @Test
  fun ownerProgressPersistsAcrossRepositories() = runTest {
    withClients("owner" to true) { (owner) ->
      val trip = publish(owner)
      val uid = owner.auth.currentUser!!.uid
      val repository = ShoppingChecklistRepositoryFirestore({ uid }, owner.firestore)
      assertEquals(OrderResult.Success(emptyMap<String, Long>()), get(repository, trip))

      assertEquals(OrderResult.Success(Unit), repository.setPurchased(trip, milk, true))
      repository.setPurchased(trip, bread, true)
      repository.setPurchased(trip, milk, false)

      // A new repository with SERVER reads proves the progress is stored, not cached.
      val fresh = ShoppingChecklistRepositoryFirestore({ uid }, owner.firestore)
      assertEquals(OrderResult.Success(mapOf("bread" to 1L)), get(fresh, trip))
    }
  }

  @Test
  fun anOfflineTickIsNeverQueuedForLater() = runTest {
    withClients("owner" to true) { (owner) ->
      val trip = publish(owner)
      val uid = owner.auth.currentUser!!.uid
      val repository = ShoppingChecklistRepositoryFirestore({ uid }, owner.firestore)
      owner.firestore.disableNetwork().await()
      val saved =
          withContext(Dispatchers.Default) {
            withTimeout(20_000) { repository.setPurchased(trip, milk, true) }
          }
      // disableNetwork does not gate transaction RPCs, so the tick may land at once or fail, but
      // nothing may stay queued: a queued write would keep this pending until the network returns.
      withContext(Dispatchers.Default) {
        withTimeout(5_000) { owner.firestore.waitForPendingWrites().await() }
      }
      owner.firestore.enableNetwork().await()
      val expected = if (saved is OrderResult.Success) mapOf("milk" to 3L) else emptyMap()
      assertEquals(OrderResult.Success(expected), get(repository, trip))
    }
  }

  @Test
  fun everyAggregatedProductCanBeCheckedAndUncheckingFirstIsANoOp() = runTest {
    withClients("owner" to true) { (owner) ->
      val trip = publish(owner)
      val uid = owner.auth.currentUser!!.uid
      val repository = ShoppingChecklistRepositoryFirestore({ uid }, owner.firestore)
      // Unchecking before any progress exists succeeds and stores nothing.
      assertEquals(OrderResult.Success(Unit), repository.setPurchased(trip, milk, false))
      assertEquals(OrderResult.Success(emptyMap<String, Long>()), get(repository, trip))

      // 21 valid accepted orders of five distinct products each aggregate to 105 products.
      val orders =
          (1..21).map { n ->
            val products = (1..5).map { OrderItem("product-$n-$it", "Product $n.$it", 100, 1) }
            Order("order-$n", trip, "requester", products, 0, OrderStatus.ACCEPTED, Instant.EPOCH)
          }
      val items = buildShoppingChecklist(trip, orders, emptyMap())
      assertEquals(105, items.size)
      for (item in items) {
        assertEquals(OrderResult.Success(Unit), repository.setPurchased(trip, item, true))
      }
      val all = items.associate { it.productId to 1L }
      assertEquals(OrderResult.Success(all), get(repository, trip))
    }
  }

  @Test
  fun productIdsAcceptedByOrderRulesCanBeCheckedAndUnchecked() = runTest {
    withClients("owner" to true) { (owner) ->
      val trip = publish(owner)
      val uid = owner.auth.currentUser!!.uid
      val repository = ShoppingChecklistRepositoryFirestore({ uid }, owner.firestore)
      // Order rules accept these IDs, but none of them is a valid Firestore document ID.
      val ids = listOf("a/b", ".", "..", "__name__", "x".repeat(2000))
      val items = ids.map { ShoppingChecklistItem(it, "Product", 2, purchased = false) }
      for (item in items) {
        assertEquals(OrderResult.Success(Unit), repository.setPurchased(trip, item, true))
      }
      assertEquals(OrderResult.Success(ids.associateWith { 2L }), get(repository, trip))
      for (item in items) {
        assertEquals(OrderResult.Success(Unit), repository.setPurchased(trip, item, false))
      }
      assertEquals(OrderResult.Success(emptyMap<String, Long>()), get(repository, trip))
    }
  }

  @Test
  fun onlyTheTripOwnerCanReadOrWriteProgress() = runTest {
    withClients("owner" to true, "other" to true, "signedOut" to false) { (owner, other, signedOut)
      ->
      val trip = publish(owner)
      val uid = owner.auth.currentUser!!.uid
      ShoppingChecklistRepositoryFirestore({ uid }, owner.firestore).setPurchased(trip, milk, true)
      val otherId = other.auth.currentUser!!.uid
      val otherRepository = ShoppingChecklistRepositoryFirestore({ otherId }, other.firestore)
      val denied = OrderResult.Error(OrderError.PermissionDenied)
      assertEquals(denied, get(otherRepository, trip))
      assertEquals(denied, otherRepository.setPurchased(trip, milk, false))
      val milkKey = documentKey("milk")
      for (client in listOf(other, signedOut)) {
        val items = items(client, trip)
        assertPermissionDenied("foreign list") { items.get(Source.SERVER).await() }
        assertPermissionDenied("foreign read") {
          items.document(milkKey).get(Source.SERVER).await()
        }
        assertPermissionDenied("foreign write") { items.document(milkKey).set(valid()).await() }
        assertPermissionDenied("foreign delete") { items.document(milkKey).delete().await() }
      }
      val checklists = owner.firestore.collection(COLLECTION)
      assertPermissionDenied("checklist list") { checklists.get(Source.SERVER).await() }
      val ownerRepository = ShoppingChecklistRepositoryFirestore({ uid }, owner.firestore)
      assertEquals(denied, get(ownerRepository, "missing-trip"))
    }
  }

  @Test
  fun malformedProgressIsRejectedOrSkippedAndEndedSessionsFail() = runTest {
    withClients("owner" to true) { (owner) ->
      val trip = publish(owner)
      val document = items(owner, trip).document(documentKey("milk"))
      val invalid =
          listOf(
              valid() + ("ownerId" to "someone"),
              valid() + ("productId" to "bread"),
              valid() + ("productId" to 1),
              valid() - "productId",
              valid() + ("quantity" to "two"),
              valid() + ("quantity" to 0),
              valid() + ("updatedAt" to Timestamp(0, 0)),
              mapOf("quantity" to 1),
          )
      for (data in invalid) assertPermissionDenied("malformed progress") {
        document.set(data).await()
      }

      var uid: String? = owner.auth.currentUser!!.uid
      val repository = ShoppingChecklistRepositoryFirestore({ uid }, owner.firestore)
      assertEquals(OrderResult.Error(OrderError.InvalidData), get(repository, "a/b"))
      // Documents written outside the rules are skipped when malformed.
      val itemsPath = "$COLLECTION/$trip/items"
      createDocumentAsOwner(itemsPath, "eggs", mapOf("productId" to "eggs", "quantity" to "two"))
      createDocumentAsOwner(itemsPath, "cheese", mapOf("quantity" to 1))
      createDocumentAsOwner(itemsPath, "bread", mapOf("productId" to "bread", "quantity" to 2))
      assertEquals(OrderResult.Success(mapOf("bread" to 2L)), get(repository, trip))
      val invalidItems = listOf(milk.copy(requiredQuantity = 0), milk.copy(productId = " "))
      for (item in invalidItems) {
        assertEquals(
            OrderResult.Error(OrderError.InvalidData),
            repository.setPurchased(trip, item, true),
        )
      }
      uid = null
      assertEquals(OrderResult.Error(OrderError.NotAuthenticated), get(repository, trip))
    }
  }

  @Test
  fun onlyTheTripOwnerCanReadTrustedLineGroups() = runTest {
    withClients("owner" to true, "other" to true, "signedOut" to false) { (owner, other, signedOut)
      ->
      val trip = publish(owner)
      createDocumentAsOwner(
          "shoppingChecklists/$trip/lineGroups",
          "item-key",
          validGroup(),
      )
      val ownerGroups = groups(owner, trip)
      ownerGroups.get(Source.SERVER).await()
      ownerGroups.document("item-key").get(Source.SERVER).await()
      for (client in listOf(other, signedOut)) {
        assertPermissionDenied("foreign group list") {
          groups(client, trip).get(Source.SERVER).await()
        }
        assertPermissionDenied("foreign group read") {
          groups(client, trip).document("item-key").get(Source.SERVER).await()
        }
      }
    }
  }

  @Test
  fun everyDirectLineGroupWriteIsDeniedIncludingForTheOwner() = runTest {
    withClients("owner" to true, "other" to true) { (owner, other) ->
      val trip = publish(owner)
      createDocumentAsOwner("shoppingChecklists/$trip/lineGroups", "item-key", validGroup())
      for (client in listOf(owner, other)) {
        val document = groups(client, trip).document("item-key")
        assertPermissionDenied("direct group create") {
          groups(client, trip).document("new").set(validGroup()).await()
        }
        assertPermissionDenied("direct group update") {
          document.update("updatedAt", FieldValue.serverTimestamp()).await()
        }
        assertPermissionDenied("direct group delete") { document.delete().await() }
      }
    }
  }

  @Test
  fun operationReceiptsAreBackendOnly() = runTest {
    withClients("owner" to true, "other" to true) { (owner, other) ->
      val trip = publish(owner)
      createDocumentAsOwner(
          "shoppingChecklists/$trip/operations",
          "operation",
          mapOf("actorId" to owner.auth.currentUser!!.uid),
      )
      for (client in listOf(owner, other)) {
        val operations =
            client.firestore
                .collection("shoppingChecklists")
                .document(trip)
                .collection("operations")
        assertPermissionDenied("receipt list") { operations.get(Source.SERVER).await() }
        assertPermissionDenied("receipt read") {
          operations.document("operation").get(Source.SERVER).await()
        }
        assertPermissionDenied("receipt write") {
          operations.document("new").set(mapOf("actorId" to "forged")).await()
        }
      }
    }
  }

  private suspend fun get(repository: ShoppingChecklistRepositoryFirestore, trip: String) =
      repository.getPurchasedQuantities(trip)

  private fun valid() =
      mapOf("productId" to "milk", "quantity" to 1, "updatedAt" to FieldValue.serverTimestamp())

  private fun items(client: EmulatorClient, trip: String) =
      client.firestore.collection(COLLECTION).document(trip).collection("items")

  private fun groups(client: EmulatorClient, trip: String) =
      client.firestore.collection("shoppingChecklists").document(trip).collection("lineGroups")

  private fun validGroup() =
      mapOf(
          "productId" to "migros:milk",
          "storeId" to "migros",
          "lines" to emptyMap<String, Any>(),
          "updatedAt" to Timestamp.now(),
      )

  /** Only the trip owner matters to the checklist rules, so other trip fields are omitted. */
  private fun publish(owner: EmulatorClient): String =
      "trip-${UUID.randomUUID()}"
          .also {
            createDocumentAsOwner("trips", it, mapOf("ownerId" to owner.auth.currentUser!!.uid))
          }

  private companion object {
    const val COLLECTION = "shoppingChecklists"
  }
}
