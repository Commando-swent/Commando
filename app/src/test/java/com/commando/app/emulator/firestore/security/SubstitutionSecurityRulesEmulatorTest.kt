package com.commando.app.emulator.firestore.security

// AI assistance: Claude Code.
import com.commando.app.data.repository.OrderError
import com.commando.app.data.repository.OrderResult
import com.commando.app.data.repository.SubstitutionRepositoryFirestore
import com.commando.app.data.repository.documentKey
import com.commando.app.model.MAX_PRODUCT_PHOTO_BYTES
import com.commando.app.model.MAX_REPLACEMENT_NAME_LENGTH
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Substitution preferences, reference photos and replacement proposals against the production
 * rules, through [SubstitutionRepositoryFirestore] and direct SDK writes (#490).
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

  private fun proposalFields(vararg changes: Pair<String, Any?>) =
      mapOf(
          "productId" to milk,
          "name" to "Oat milk",
          "unitPriceCents" to 250,
          "response" to "PENDING",
          "proposedAt" to FieldValue.serverTimestamp(),
      ) + changes

  /** [client]'s direct batch of milk's replacement photo and [proposal] at [key]. */
  private fun Setup.proposalBatch(
      client: EmulatorClient,
      proposal: Map<String, Any?> = proposalFields(),
      key: String = documentKey(milk),
  ) =
      client.firestore
          .batch()
          .set(ref(client, "productPhotos", "REPLACEMENT_${documentKey(milk)}"), photoFields())
          .set(ref(client, "replacementProposals", key), proposal)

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
        s.requester.firestore
            .collection("orders/${s.orderId}/productPhotos")
            .get(Source.SERVER)
            .await()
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

  // ---- Proposals ----

  @Test
  fun commandoProposalIsReadByBothParticipants() = runTest {
    withOrder(OrderStatus.PENDING) { s ->
      assertEquals(
          ok,
          repo(s.requester).setPreference(s.orderId, milk, SubstitutionPreference.ASK_ME),
      )
      updateDocumentAsOwner("orders/${s.orderId}", mapOf("status" to "ACCEPTED"))
      assertEquals(
          OrderResult.Success(null),
          repo(s.requester).loadReplacementPhoto(s.orderId, milk),
      )
      assertEquals(ok, repo(s.owner).proposeReplacement(s.orderId, milk, "Oat milk", 250, photo))
      val key = documentKey(milk)
      for (reader in listOf(s.requester, s.owner)) {
        val data =
            s.ref(reader, "replacementProposals", key).get(Source.SERVER).await().data.orEmpty()
        assertEquals(
            setOf("productId", "name", "unitPriceCents", "response", "proposedAt"),
            data.keys,
        )
        assertEquals(milk, data["productId"])
        assertEquals("Oat milk", data["name"])
        assertEquals(250L, data["unitPriceCents"])
        assertEquals("PENDING", data["response"])
        assertNotNull(data["proposedAt"])
        val loaded = repo(reader).loadReplacementPhoto(s.orderId, milk)
        assertArrayEquals(photo, (loaded as OrderResult.Success).data)
      }
      val listed =
          s.requester.firestore
              .collection("orders/${s.orderId}/replacementProposals")
              .get(Source.SERVER)
              .await()
      assertEquals(1, listed.size())
      for (client in listOf(s.outsider, s.signedOut)) {
        assertPermissionDenied("proposal get") {
          s.ref(client, "replacementProposals", key).get(Source.SERVER).await()
        }
        assertPermissionDenied("proposal list") {
          client.firestore
              .collection("orders/${s.orderId}/replacementProposals")
              .get(Source.SERVER)
              .await()
        }
        assertPermissionDenied("replacement photo get") {
          s.ref(client, "productPhotos", "REPLACEMENT_$key").get(Source.SERVER).await()
        }
      }
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.outsider).loadReplacementPhoto(s.orderId, milk),
      )
      assertEquals(
          denied(OrderError.NotAuthenticated),
          repo(s.signedOut).loadReplacementPhoto(s.orderId, milk),
      )
    }
  }

  @Test
  fun onlyTheCommandoCanProposeAndOnlyOnAnAcceptedOrder() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      for (client in listOf(s.requester, s.outsider)) {
        assertEquals(
            denied(OrderError.PermissionDenied),
            repo(client).proposeReplacement(s.orderId, milk, "Oat milk", 250, photo),
        )
      }
      assertEquals(
          denied(OrderError.NotAuthenticated),
          repo(s.signedOut).proposeReplacement(s.orderId, milk, "Oat milk", 250, photo),
      )
      assertPermissionDenied("signed-out proposal") {
        s.proposalBatch(s.signedOut).commit().await()
      }
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.owner).proposeReplacement(s.orderId, "eggs", "Oat milk", 250, photo),
      )
    }
    for (status in listOf(OrderStatus.PENDING, OrderStatus.READY_FOR_HANDOFF)) {
      withOrder(status) { s ->
        assertEquals(
            denied(OrderError.PermissionDenied),
            repo(s.owner).proposeReplacement(s.orderId, milk, "Oat milk", 250, photo),
        )
      }
    }
  }

  @Test
  fun skipPreferenceBlocksProposalAndStoresNoPhoto() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      s.seedSkipPreference(milk)
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.owner).proposeReplacement(s.orderId, milk, "Oat milk", 250, photo),
      )
      assertEquals(
          OrderResult.Success(null),
          repo(s.requester).loadReplacementPhoto(s.orderId, milk),
      )
      val proposal =
          s.ref(s.requester, "replacementProposals", documentKey(milk)).get(Source.SERVER).await()
      assertFalse(proposal.exists())
      // No saved preference counts as "Ask me".
      assertEquals(ok, repo(s.owner).proposeReplacement(s.orderId, bread, "Rye", 300, photo))
    }
  }

  @Test
  fun proposalNameIsStoredTrimmed() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      assertEquals(
          ok,
          repo(s.owner).proposeReplacement(s.orderId, milk, "  Oat milk  ", 250, photo),
      )
      val proposal =
          s.ref(s.requester, "replacementProposals", documentKey(milk)).get(Source.SERVER).await()
      assertEquals("Oat milk", proposal.getString("name"))
    }
  }

  @Test
  fun proposalIsWrittenOnceAndCannotBeChangedOrDeleted() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      val key = documentKey(milk)
      assertEquals(ok, repo(s.owner).proposeReplacement(s.orderId, milk, "Oat milk", 250, photo))
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.owner).proposeReplacement(s.orderId, milk, "Soy milk", 300, photo),
      )
      val photoRef = s.ref(s.owner, "productPhotos", "REPLACEMENT_$key")
      assertPermissionDenied("photo rewrite") {
        photoRef.set(photoFields(Blob.fromBytes(ByteArray(8)))).await()
      }
      assertPermissionDenied("name update") {
        s.ref(s.owner, "replacementProposals", key).update("name", "Free item").await()
      }
      // 1c flips this assertion when the requester's answer is added.
      assertPermissionDenied("requester answer") {
        s.ref(s.requester, "replacementProposals", key)
            .update(mapOf("response" to "ACCEPTED", "respondedAt" to FieldValue.serverTimestamp()))
            .await()
      }
      for (client in listOf(s.requester, s.owner)) {
        assertPermissionDenied("proposal delete") {
          s.ref(client, "replacementProposals", key).delete().await()
        }
      }
      assertPermissionDenied("photo delete") { photoRef.delete().await() }
      val data =
          s.ref(s.requester, "replacementProposals", key).get(Source.SERVER).await().data.orEmpty()
      assertEquals("Oat milk", data["name"])
      assertEquals(250L, data["unitPriceCents"])
      assertEquals("PENDING", data["response"])
      val loaded = repo(s.requester).loadReplacementPhoto(s.orderId, milk)
      assertArrayEquals(photo, (loaded as OrderResult.Success).data)
    }
  }

  @Test
  fun invalidProposalInputIsRejectedAndPartsCannotBeWrittenAlone() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      val invalid = denied(OrderError.InvalidData)
      val tooLong = "a".repeat(MAX_REPLACEMENT_NAME_LENGTH + 1)
      for ((name, price) in listOf("   " to 100, tooLong to 100, "Oat" to -1)) {
        assertEquals(invalid, repo(s.owner).proposeReplacement(s.orderId, milk, name, price, photo))
      }
      for (size in listOf(0, MAX_PRODUCT_PHOTO_BYTES + 1)) {
        assertEquals(
            invalid,
            repo(s.owner).proposeReplacement(s.orderId, milk, "Oat", 1, ByteArray(size)),
        )
      }
      val key = documentKey(milk)
      assertPermissionDenied("proposal without photo") {
        s.ref(s.owner, "replacementProposals", key).set(proposalFields()).await()
      }
      assertPermissionDenied("photo without proposal") {
        s.ref(s.owner, "productPhotos", "REPLACEMENT_$key").set(photoFields()).await()
      }
      val proposal = s.ref(s.owner, "replacementProposals", key).get(Source.SERVER).await()
      assertFalse(proposal.exists())
    }
  }

  @Test
  fun directProposalWritesWithWrongShapeAreDenied() = runTest {
    // Pins the Kotlin bound to the literal 100 in firestore.rules; change both together.
    assertEquals(100, MAX_REPLACEMENT_NAME_LENGTH)
    withOrder(OrderStatus.ACCEPTED) { s ->
      val cases =
          listOf(
              "extra field" to proposalFields("extra" to 1),
              "missing response" to (proposalFields() - "response"),
              "answered response" to proposalFields("response" to "ACCEPTED"),
              "client proposedAt" to proposalFields("proposedAt" to Timestamp(0, 0)),
              "blank name" to proposalFields("name" to "   "),
              "non-string name" to proposalFields("name" to 7),
              "long name" to proposalFields("name" to "a".repeat(MAX_REPLACEMENT_NAME_LENGTH + 1)),
              "astral name over limit" to
                  proposalFields(
                      "name" to "a".repeat(MAX_REPLACEMENT_NAME_LENGTH - 1) + "\uD83D\uDE00"
                  ),
              "negative price" to proposalFields("unitPriceCents" to -1),
              "fractional price" to proposalFields("unitPriceCents" to 2.5),
          )
      for ((description, fields) in cases) {
        assertPermissionDenied(description) { s.proposalBatch(s.owner, fields).commit().await() }
      }
      assertPermissionDenied("key of another item") {
        s.proposalBatch(s.owner, key = documentKey(bread)).commit().await()
      }
      val boundary =
          proposalFields("name" to "a".repeat(MAX_REPLACEMENT_NAME_LENGTH), "unitPriceCents" to 0)
      s.proposalBatch(s.owner, boundary).commit().await()
    }
  }

  @Test
  fun proposalNeedsAVerifiedCampusAccount() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      assertCampusWriteRequiresEligibility(s.owner) { actor ->
        s.proposalBatch(actor).commit().await()
      }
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
      val blankUid = SubstitutionRepositoryFirestore({ " " }, s.requester.firestore)
      assertEquals(denied(OrderError.NotAuthenticated), blankUid.getPreferences(s.orderId))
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
        assertEquals(invalid, repository.proposeReplacement(orderId, milk, "Oat", 1, photo))
        assertEquals(invalid, repository.loadReplacementPhoto(orderId, milk))
      }
      for (productId in listOf(" ", "")) {
        assertEquals(
            invalid,
            repository.setPreference(s.orderId, productId, SubstitutionPreference.SKIP),
        )
        assertEquals(invalid, repository.saveReferencePhoto(s.orderId, productId, photo))
        assertEquals(invalid, repository.loadReferencePhoto(s.orderId, productId))
        assertEquals(invalid, repository.proposeReplacement(s.orderId, productId, "Oat", 1, photo))
        assertEquals(invalid, repository.loadReplacementPhoto(s.orderId, productId))
      }
    }
  }
}
