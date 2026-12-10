package com.commando.app.emulator.firestore.security

// AI assistance: OpenAI Codex. #593 production-rule checks for trusted checklist progress.
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Source
import java.util.UUID
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ShoppingChecklistFirestoreSecurityRulesEmulatorTest {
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
  fun legacyItemsAreReadOnlyForTheOwner() = runTest {
    withClients("owner" to true) { (owner) ->
      val trip = publish(owner)
      createDocumentAsOwner(
          "shoppingChecklists/$trip/items",
          "legacy",
          mapOf("productId" to "milk", "quantity" to 1L),
      )
      val items =
          owner.firestore.collection("shoppingChecklists").document(trip).collection("items")
      items.document("legacy").get(Source.SERVER).await()
      assertPermissionDenied("legacy item create") {
        items.document("new").set(mapOf("productId" to "milk")).await()
      }
      assertPermissionDenied("legacy item update") {
        items.document("legacy").update("quantity", 2L).await()
      }
      assertPermissionDenied("legacy item delete") { items.document("legacy").delete().await() }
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

  private fun groups(client: EmulatorClient, trip: String) =
      client.firestore.collection("shoppingChecklists").document(trip).collection("lineGroups")

  private fun validGroup() =
      mapOf(
          "productId" to "migros:milk",
          "storeId" to "migros",
          "lines" to emptyMap<String, Any>(),
          "updatedAt" to Timestamp.now(),
      )

  private fun publish(owner: EmulatorClient): String =
      "trip-${UUID.randomUUID()}"
          .also {
            createDocumentAsOwner("trips", it, mapOf("ownerId" to owner.auth.currentUser!!.uid))
          }
}
