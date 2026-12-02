package com.commando.app.emulator.firestore.security

// AI assistance: Claude Code.
import com.commando.app.data.repository.OrderError
import com.commando.app.data.repository.OrderResult
import com.commando.app.data.repository.SubstitutionRepositoryFirestore
import com.commando.app.data.repository.documentKey
import com.commando.app.model.MAX_PRODUCT_PHOTO_BYTES
import com.commando.app.model.OrderStatus
import com.commando.app.model.SubstitutionPreference
import com.google.firebase.Timestamp
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Source
import java.time.Instant
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Substitution preferences and reference photos against the production rules, through
 * [SubstitutionRepositoryFirestore] and direct SDK writes (#490).
 */
@RunWith(RobolectricTestRunner::class)
class SubstitutionSecurityRulesEmulatorTest {
  private val milk = "milk"
  private val bread = "bread/rye"
  private val photo = ByteArray(16) { it.toByte() }
  private val ok = OrderResult.Success(Unit)

  private class Setup(
      val owner: EmulatorClient,
      val requester: EmulatorClient,
      val outsider: EmulatorClient,
      val signedOut: EmulatorClient,
      val orderId: String,
  ) {
    fun ref(client: EmulatorClient, collection: String, documentId: String): DocumentReference =
        client.firestore
            .collection("orders")
            .document(orderId)
            .collection(collection)
            .document(documentId)
  }

  private fun repo(client: EmulatorClient) =
      SubstitutionRepositoryFirestore({ client.auth.currentUser?.uid }, client.firestore)

  private fun photoFields(value: Any = Blob.fromBytes(photo)) =
      mapOf("productId" to milk, "photo" to value, "updatedAt" to FieldValue.serverTimestamp())

  private fun preferenceFields() =
      mapOf(
          "productId" to milk,
          "preference" to "SKIP",
          "updatedAt" to FieldValue.serverTimestamp(),
      )

  private fun denied(error: OrderError) = OrderResult.Error(error)

  private suspend fun withOrder(
      status: OrderStatus,
      test: suspend (Setup) -> Unit,
  ) {
    withClients("owner" to true, "requester" to true, "outsider" to true, "signedOut" to false) {
        (owner, requester, outsider, signedOut) ->
      val id = owner.app.name
      createDocumentAsOwner(
          "trips",
          id,
          mapOf("ownerId" to owner.auth.currentUser!!.uid, "status" to "PUBLISHED"),
      )
      createDocumentAsOwner(
          "orders",
          id,
          mapOf(
              "tripId" to id,
              "requesterId" to requester.auth.currentUser!!.uid,
              "status" to status.name,
              "items" to
                  listOf(milk, bread).map {
                    mapOf(
                        "productId" to it,
                        "name" to it,
                        "unitPriceCents" to 100,
                        "quantity" to 1,
                    )
                  },
          ),
      )
      test(Setup(owner, requester, outsider, signedOut, id))
    }
  }

  private fun Setup.seedSkipPreference(productId: String = milk) =
      createDocumentAsOwner(
          "orders/$orderId/substitutionPreferences",
          documentKey(productId),
          mapOf(
              "productId" to productId,
              "preference" to "SKIP",
              "updatedAt" to Timestamp(Instant.now().epochSecond, 0),
          ),
      )

  // ---- Preferences ----

  @Test
  fun requesterPreferenceIsReadByBothParticipants() = runTest {
    withOrder(OrderStatus.PENDING) { s ->
      assertEquals(
          OrderResult.Success(emptyMap<String, SubstitutionPreference>()),
          repo(s.requester).getPreferences(s.orderId),
      )
      assertEquals(
          ok,
          repo(s.requester).setPreference(s.orderId, milk, SubstitutionPreference.SKIP),
      )
      for (reader in listOf(s.requester, s.owner)) {
        val saved = (repo(reader).getPreferences(s.orderId) as OrderResult.Success).data
        assertEquals(mapOf(milk to SubstitutionPreference.SKIP), saved)
      }
      // The slash in the product ID is hashed into a valid document key.
      assertEquals(
          ok,
          repo(s.requester).setPreference(s.orderId, bread, SubstitutionPreference.ASK_ME),
      )
      assertEquals(
          mapOf(milk to SubstitutionPreference.SKIP, bread to SubstitutionPreference.ASK_ME),
          (repo(s.owner).getPreferences(s.orderId) as OrderResult.Success).data,
      )
    }
  }

  @Test
  fun getPreferencesSkipsMalformedDocuments() = runTest {
    withOrder(OrderStatus.PENDING) { s ->
      s.seedSkipPreference(milk)
      createDocumentAsOwner(
          "orders/${s.orderId}/substitutionPreferences",
          "bad-value",
          mapOf("productId" to bread, "preference" to "MAYBE"),
      )
      createDocumentAsOwner(
          "orders/${s.orderId}/substitutionPreferences",
          "bad-id",
          mapOf("productId" to 7, "preference" to "SKIP"),
      )
      assertEquals(
          OrderResult.Success(mapOf(milk to SubstitutionPreference.SKIP)),
          repo(s.requester).getPreferences(s.orderId),
      )
    }
  }

  @Test
  fun nonRequesterCannotSetPreferenceAndSignedOutIsNotAuthenticated() = runTest {
    withOrder(OrderStatus.PENDING) { s ->
      val skip = SubstitutionPreference.SKIP
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.owner).setPreference(s.orderId, milk, skip),
      )
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.outsider).setPreference(s.orderId, milk, skip),
      )
      assertEquals(
          denied(OrderError.NotAuthenticated),
          repo(s.signedOut).setPreference(s.orderId, milk, skip),
      )
      assertEquals(denied(OrderError.NotAuthenticated), repo(s.signedOut).getPreferences(s.orderId))
    }
  }

  @Test
  fun preferenceIsRejectedOnAcceptedOrderAndForProductNotInTheOrder() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.requester).setPreference(s.orderId, milk, SubstitutionPreference.SKIP),
      )
    }
    withOrder(OrderStatus.PENDING) { s ->
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.requester).setPreference(s.orderId, "eggs", SubstitutionPreference.SKIP),
      )
    }
  }

  @Test
  fun directPreferenceWritesWithWrongShapeAreDenied() = runTest {
    withOrder(OrderStatus.PENDING) { s ->
      val key = documentKey(milk)
      val valid = preferenceFields()
      assertPermissionDenied("wrong key") {
        s.ref(s.requester, "substitutionPreferences", "wrong").set(valid).await()
      }
      assertPermissionDenied("extra field") {
        s.ref(s.requester, "substitutionPreferences", key).set(valid + ("extra" to 1)).await()
      }
      assertPermissionDenied("unknown preference") {
        s.ref(s.requester, "substitutionPreferences", key)
            .set(valid + ("preference" to "MAYBE"))
            .await()
      }
      assertPermissionDenied("client updatedAt") {
        s.ref(s.requester, "substitutionPreferences", key)
            .set(valid + ("updatedAt" to Timestamp(0, 0)))
            .await()
      }
      s.ref(s.requester, "substitutionPreferences", key).set(valid).await()
      assertPermissionDenied("delete") {
        s.ref(s.requester, "substitutionPreferences", key).delete().await()
      }
    }
  }

  @Test
  fun preferenceWriteNeedsAVerifiedCampusAccount() = runTest {
    withOrder(OrderStatus.PENDING) { s ->
      assertCampusWriteRequiresEligibility(s.requester) { actor ->
        s.ref(actor, "substitutionPreferences", documentKey(milk)).set(preferenceFields()).await()
      }
    }
  }

  @Test
  fun outsiderAndSignedOutAreDeniedDirectly() = runTest {
    withOrder(OrderStatus.PENDING) { s ->
      s.seedSkipPreference()
      assertEquals(ok, repo(s.requester).saveReferencePhoto(s.orderId, milk, photo))
      val photoId = "REFERENCE_${documentKey(milk)}"
      for (client in listOf(s.outsider, s.signedOut)) {
        assertPermissionDenied("get") {
          s.ref(client, "substitutionPreferences", documentKey(milk)).get(Source.SERVER).await()
        }
        assertPermissionDenied("list") {
          client.firestore
              .collection("orders/${s.orderId}/substitutionPreferences")
              .get(Source.SERVER)
              .await()
        }
        assertPermissionDenied("photo get") {
          s.ref(client, "productPhotos", photoId).get(Source.SERVER).await()
        }
      }
      assertPermissionDenied("signed-out preference write") {
        s.ref(s.signedOut, "substitutionPreferences", documentKey(milk))
            .set(preferenceFields())
            .await()
      }
      assertPermissionDenied("signed-out photo write") {
        s.ref(s.signedOut, "productPhotos", photoId).set(photoFields()).await()
      }
    }
  }

  // ---- Photos ----

  @Test
  fun referencePhotoIsSharedWithTheCommandoButNotWithOthers() = runTest {
    withOrder(OrderStatus.PENDING) { s ->
      assertEquals(OrderResult.Success(null), repo(s.requester).loadReferencePhoto(s.orderId, milk))
      assertEquals(ok, repo(s.requester).saveReferencePhoto(s.orderId, milk, photo))
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.owner).saveReferencePhoto(s.orderId, milk, photo),
      )
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.outsider).saveReferencePhoto(s.orderId, milk, photo),
      )
      // The Commando shops once the order is accepted and still reads the photo.
      updateDocumentAsOwner("orders/${s.orderId}", mapOf("status" to "ACCEPTED"))
      for (reader in listOf(s.requester, s.owner)) {
        val loaded = repo(reader).loadReferencePhoto(s.orderId, milk)
        assertArrayEquals(photo, (loaded as OrderResult.Success).data)
      }
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.outsider).loadReferencePhoto(s.orderId, milk),
      )
      assertEquals(
          denied(OrderError.NotAuthenticated),
          repo(s.signedOut).loadReferencePhoto(s.orderId, milk),
      )
    }
  }

  @Test
  fun photoSizeIsValidatedByRepositoryAndRules() = runTest {
    // Pins the Kotlin bound to the literal 204800 in firestore.rules; change both together.
    assertEquals(200 * 1024, MAX_PRODUCT_PHOTO_BYTES)
    withOrder(OrderStatus.PENDING) { s ->
      for (size in listOf(0, MAX_PRODUCT_PHOTO_BYTES + 1)) {
        assertEquals(
            denied(OrderError.InvalidData),
            repo(s.requester).saveReferencePhoto(s.orderId, milk, ByteArray(size)),
        )
      }
      val ref = s.ref(s.requester, "productPhotos", "REFERENCE_${documentKey(milk)}")
      assertPermissionDenied("oversized photo") {
        ref.set(photoFields(Blob.fromBytes(ByteArray(MAX_PRODUCT_PHOTO_BYTES + 1)))).await()
      }
      assertPermissionDenied("empty photo") {
        ref.set(photoFields(Blob.fromBytes(ByteArray(0)))).await()
      }
      assertPermissionDenied("non-bytes photo") { ref.set(photoFields("not bytes")).await() }
      ref.set(photoFields(Blob.fromBytes(ByteArray(MAX_PRODUCT_PHOTO_BYTES)))).await()
    }
  }

  @Test
  fun photoIdIsBoundToTheRequesterReferenceKeyAndPendingOrder() = runTest {
    withOrder(OrderStatus.PENDING) { s ->
      assertPermissionDenied("replacement photo id") {
        s.ref(s.requester, "productPhotos", "REPLACEMENT_${documentKey(milk)}")
            .set(photoFields())
            .await()
      }
      assertPermissionDenied("wrong photo id") {
        s.ref(s.requester, "productPhotos", "REFERENCE_wrong").set(photoFields()).await()
      }
      assertPermissionDenied("photo list") {
        s.requester.firestore.collection("orders/${s.orderId}/productPhotos").get().await()
      }
      assertEquals(ok, repo(s.requester).saveReferencePhoto(s.orderId, milk, photo))
      assertPermissionDenied("photo delete") {
        s.ref(s.requester, "productPhotos", "REFERENCE_${documentKey(milk)}").delete().await()
      }
    }
    withOrder(OrderStatus.ACCEPTED) { s ->
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.requester).saveReferencePhoto(s.orderId, milk, photo),
      )
    }
  }

  // ---- Session ----

  @Test
  fun sessionChangeDuringTheOperationIsNotAuthenticated() = runTest {
    withOrder(OrderStatus.PENDING) { s ->
      val uid = s.requester.auth.currentUser!!.uid
      var calls = 0
      val changing =
          SubstitutionRepositoryFirestore(
              { if (++calls == 1) uid else "another-user" },
              s.requester.firestore,
          )
      assertEquals(
          denied(OrderError.NotAuthenticated),
          changing.setPreference(s.orderId, milk, SubstitutionPreference.SKIP),
      )
    }
  }

  @Test
  fun invalidIdentifiersAreRejectedWithoutNetwork() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      val repository = repo(s.requester)
      val invalid = denied(OrderError.InvalidData)
      for (orderId in listOf("", "a/b")) {
        assertEquals(invalid, repository.getPreferences(orderId))
        assertEquals(invalid, repository.setPreference(orderId, milk, SubstitutionPreference.SKIP))
        assertEquals(invalid, repository.saveReferencePhoto(orderId, milk, photo))
        assertEquals(invalid, repository.loadReferencePhoto(orderId, milk))
      }
      for (productId in listOf(" ", "")) {
        assertEquals(
            invalid,
            repository.setPreference(s.orderId, productId, SubstitutionPreference.SKIP),
        )
        assertEquals(invalid, repository.saveReferencePhoto(s.orderId, productId, photo))
        assertEquals(invalid, repository.loadReferencePhoto(s.orderId, productId))
      }
    }
  }
}
