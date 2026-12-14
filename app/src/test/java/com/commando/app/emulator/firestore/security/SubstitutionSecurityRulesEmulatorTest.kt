package com.commando.app.emulator.firestore.security

// AI assistance: Claude Code; interrupted proposal and confirmed skips (#655), proposal events
// (#656), no substitution after settlement (#675).
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.notifications.NotificationRepositoryFirestore
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.SubstitutionRepositoryFirestore
import com.commando.app.data.repository.orders.documentKey
import com.commando.app.data.repository.parseEmulatorHostAndPort
import com.commando.app.emulator.auth.FirebaseAuthEmulator
import com.commando.app.model.MAX_PRODUCT_PHOTO_BYTES
import com.commando.app.model.MAX_REPLACEMENT_NAME_LENGTH
import com.commando.app.model.NotificationEventType
import com.commando.app.model.OrderStatus
import com.commando.app.model.REPLACEMENT_ANSWER_WINDOW_MINUTES
import com.commando.app.model.ReplacementStatus
import com.commando.app.model.SubstitutionPreference
import com.google.firebase.Timestamp
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Source
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Substitution preferences, reference photos, replacement proposals and their answers against the
 * production rules, through [SubstitutionRepositoryFirestore] and direct SDK writes (#490).
 */
@RunWith(RobolectricTestRunner::class)
class SubstitutionSecurityRulesEmulatorTest {
  private val milk = "milk"
  private val bread = "bread/rye"
  private val photo = ByteArray(16) { it.toByte() }
  private val ok = RepositoryResult.Success(Unit)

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

  private val window = Duration.ofMinutes(REPLACEMENT_ANSWER_WINDOW_MINUTES)
  private val early = window.minusMinutes(1)
  private val late = window.plusMinutes(1)

  private fun repo(client: EmulatorClient, clock: Clock = Clock.systemUTC()) =
      SubstitutionRepositoryFirestore(
          { client.auth.currentUser?.uid },
          client.firestore,
          clock = clock,
      )

  private fun answerFields(
      response: String = "ACCEPTED",
      respondedAt: Any = FieldValue.serverTimestamp(),
  ) = mapOf("response" to response, "respondedAt" to respondedAt)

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

  /**
   * [client]'s direct batch of milk's replacement photo and [proposal] at [key], with milk's
   * requester event unless [withEvent] is false.
   */
  private fun Setup.proposalBatch(
      client: EmulatorClient,
      proposal: Map<String, Any?> = proposalFields(),
      key: String = documentKey(milk),
      withEvent: Boolean = true,
  ) =
      client.firestore
          .batch()
          .set(ref(client, "productPhotos", "REPLACEMENT_${documentKey(milk)}"), photoFields())
          .set(ref(client, "replacementProposals", key), proposal)
          .apply { if (withEvent) set(eventRef(client), eventFields()) }

  /** The requester's notification inbox, read through the production repository. */
  private suspend fun Setup.requesterInbox() =
      NotificationRepositoryFirestore({ requester.auth.currentUser?.uid }, requester.firestore)
          .getNotifications()

  /** [client]'s reference to the REPLACEMENT_PROPOSED event of the item at [key]. */
  private fun Setup.eventRef(client: EmulatorClient, key: String = documentKey(milk)) =
      client.firestore
          .collection("orderEvents")
          .document(NotificationEventType.REPLACEMENT_PROPOSED.itemEventId(orderId, key))

  /** Valid fields of a REPLACEMENT_PROPOSED event for the requester, with [changes] applied. */
  private fun Setup.eventFields(vararg changes: Pair<String, Any?>) =
      mapOf(
          "orderId" to orderId,
          "recipientId" to requester.auth.currentUser!!.uid,
          "type" to "REPLACEMENT_PROPOSED",
          "occurredAt" to FieldValue.serverTimestamp(),
      ) + changes

  private fun denied(error: OrderError) = RepositoryResult.Error(error)

  private suspend fun withOrder(
      status: OrderStatus,
      test: suspend (Setup) -> Unit,
  ) {
    withClients("owner" to true, "requester" to true, "outsider" to true, "signedOut" to false) {
        (owner, requester, outsider, signedOut) ->
      val id = owner.app.name
      seedOrder(owner, requester, id, status)
      test(Setup(owner, requester, outsider, signedOut, id))
    }
  }

  /** Seeds trip and order [id] of [owner] for [requester], with milk and bread at [status]. */
  private fun seedOrder(
      owner: EmulatorClient,
      requester: EmulatorClient,
      id: String,
      status: OrderStatus,
  ) {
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
            "totalCents" to 200,
        ),
    )
  }

  /** Seeds milk's PENDING proposal as the emulator owner, [age] old, with [changes] applied. */
  private fun Setup.seedProposal(
      age: Duration = Duration.ZERO,
      vararg changes: Pair<String, Any?>,
  ) =
      createDocumentAsOwner(
          "orders/$orderId/replacementProposals",
          documentKey(milk),
          proposalFields(
              "proposedAt" to Timestamp(Instant.now().minus(age).epochSecond, 0),
              *changes,
          ),
      )

  private suspend fun Setup.storedProposal() =
      ref(requester, "replacementProposals", documentKey(milk)).get(Source.SERVER).await()

  private suspend fun Setup.assertStoredPending() {
    val stored = storedProposal()
    assertEquals("PENDING", stored.getString("response"))
    assertFalse(stored.data.orEmpty().containsKey("respondedAt"))
  }

  private fun Setup.milkProposal(client: EmulatorClient) =
      ref(client, "replacementProposals", documentKey(milk))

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
          RepositoryResult.Success(emptyMap<String, SubstitutionPreference>()),
          repo(s.requester).getPreferences(s.orderId),
      )
      assertEquals(
          ok,
          repo(s.requester).setPreference(s.orderId, milk, SubstitutionPreference.SKIP),
      )
      for (reader in listOf(s.requester, s.owner)) {
        val saved = (repo(reader).getPreferences(s.orderId) as RepositoryResult.Success).data
        assertEquals(mapOf(milk to SubstitutionPreference.SKIP), saved)
      }
      // The slash in the product ID is hashed into a valid document key.
      assertEquals(
          ok,
          repo(s.requester).setPreference(s.orderId, bread, SubstitutionPreference.ASK_ME),
      )
      assertEquals(
          mapOf(milk to SubstitutionPreference.SKIP, bread to SubstitutionPreference.ASK_ME),
          (repo(s.owner).getPreferences(s.orderId) as RepositoryResult.Success).data,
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
          RepositoryResult.Success(mapOf(milk to SubstitutionPreference.SKIP)),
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
      assertEquals(
          RepositoryResult.Success(null),
          repo(s.requester).loadReferencePhoto(s.orderId, milk),
      )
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
        assertArrayEquals(photo, (loaded as RepositoryResult.Success).data)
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
          RepositoryResult.Success(null),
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
        assertArrayEquals(photo, (loaded as RepositoryResult.Success).data)
        val replacements =
            (repo(reader).getReplacements(s.orderId) as RepositoryResult.Success).data
        assertEquals(setOf(milk), replacements.keys)
        assertEquals("Oat milk", replacements.getValue(milk).name)
        assertEquals(250, replacements.getValue(milk).unitPriceCents)
      }
      // A proposal written outside the app with a missing field is skipped (#657).
      createDocumentAsOwner(
          "orders/${s.orderId}/replacementProposals",
          documentKey(bread),
          mapOf("productId" to bread, "name" to "Rye"),
      )
      val replacements = repo(s.requester).getReplacements(s.orderId)
      assertEquals(setOf(milk), (replacements as RepositoryResult.Success).data.keys)
      val listed =
          s.requester.firestore
              .collection("orders/${s.orderId}/replacementProposals")
              .get(Source.SERVER)
              .await()
      // The direct list still returns the malformed proposal that the repository skips.
      assertEquals(2, listed.size())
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
          denied(OrderError.PermissionDenied),
          repo(s.outsider).getReplacements(s.orderId),
      )
      assertEquals(
          denied(OrderError.NotAuthenticated),
          repo(s.signedOut).getReplacements(s.orderId),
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
          RepositoryResult.Success(null),
          repo(s.requester).loadReplacementPhoto(s.orderId, milk),
      )
      val proposal =
          s.ref(s.requester, "replacementProposals", documentKey(milk)).get(Source.SERVER).await()
      assertFalse(proposal.exists())
      // No saved preference counts as "Ask me".
      assertEquals(ok, repo(s.owner).proposeReplacement(s.orderId, bread, "Rye", 300, photo))
    }
  }

  // ---- Confirmed skips (#655) ----

  private fun Setup.skipRef(client: EmulatorClient, productId: String = milk) =
      ref(client, "skippedItems", documentKey(productId))

  private fun skipFields(productId: String = milk) =
      mapOf("productId" to productId, "skippedAt" to FieldValue.serverTimestamp())

  @Test
  fun commandoConfirmsASkipItItemOnceAndBothParticipantsReadIt() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      s.seedSkipPreference(milk)
      assertEquals(ok, repo(s.owner).skipItem(s.orderId, milk))
      // A repeat, e.g. after a lost reply, finds the skip and changes nothing.
      assertEquals(ok, repo(s.owner).skipItem(s.orderId, milk))
      for (reader in listOf(s.requester, s.owner)) {
        val data = s.skipRef(reader).get(Source.SERVER).await().data.orEmpty()
        assertEquals(setOf("productId", "skippedAt"), data.keys)
        assertEquals(milk, data["productId"])
        assertEquals(
            1,
            reader.firestore
                .collection("orders/${s.orderId}/skippedItems")
                .get(Source.SERVER)
                .await()
                .size(),
        )
      }
      for (client in listOf(s.outsider, s.signedOut)) {
        assertPermissionDenied("outsider get") { s.skipRef(client).get(Source.SERVER).await() }
      }
      assertPermissionDenied("update") {
        s.skipRef(s.owner).update("skippedAt", FieldValue.serverTimestamp()).await()
      }
      assertPermissionDenied("delete") { s.skipRef(s.owner).delete().await() }
    }
  }

  @Test
  fun onlyTheCommandoSkipsOnlyASkipItItemOfAnAcceptedUnsettledOrder() = runTest {
    val deniedSkip = denied(OrderError.PermissionDenied)
    withOrder(OrderStatus.ACCEPTED) { s ->
      s.seedSkipPreference(milk)
      // No saved preference means "Ask me": that item gets a proposal, not a skip.
      assertEquals(deniedSkip, repo(s.owner).skipItem(s.orderId, bread))
      assertEquals(deniedSkip, repo(s.requester).skipItem(s.orderId, milk))
      assertEquals(deniedSkip, repo(s.outsider).skipItem(s.orderId, milk))
      assertEquals(
          denied(OrderError.NotAuthenticated),
          repo(s.signedOut).skipItem(s.orderId, milk),
      )
      createDocumentAsOwner("orderSettlements", s.orderId, mapOf("status" to "CONFIRMED"))
      assertEquals(deniedSkip, repo(s.owner).skipItem(s.orderId, milk))
      assertFalse(s.skipRef(s.requester).get(Source.SERVER).await().exists())
    }
    withOrder(OrderStatus.PENDING) { s ->
      s.seedSkipPreference(milk)
      assertEquals(deniedSkip, repo(s.owner).skipItem(s.orderId, milk))
      updateDocumentAsOwner("orders/${s.orderId}", mapOf("status" to "READY_FOR_HANDOFF"))
      assertEquals(deniedSkip, repo(s.owner).skipItem(s.orderId, milk))
    }
  }

  @Test
  fun directSkipWritesWithWrongShapeAreDenied() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      s.seedSkipPreference(milk)
      assertPermissionDenied("wrong key") {
        s.ref(s.owner, "skippedItems", "wrong").set(skipFields()).await()
      }
      assertPermissionDenied("extra field") {
        s.skipRef(s.owner).set(skipFields() + ("extra" to 1)).await()
      }
      assertPermissionDenied("client skippedAt") {
        s.skipRef(s.owner).set(skipFields() + ("skippedAt" to Timestamp(0, 0))).await()
      }
      assertPermissionDenied("product not in the order") {
        s.ref(s.owner, "skippedItems", documentKey("pear")).set(skipFields("pear")).await()
      }
      s.skipRef(s.owner).set(skipFields()).await()
    }
  }

  @Test
  fun skipNeedsAVerifiedCampusAccount() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      s.seedSkipPreference(milk)
      assertCampusWriteRequiresEligibility(s.owner) { actor ->
        s.skipRef(actor).set(skipFields()).await()
      }
    }
  }

  @Test
  fun interruptedProposalIsNeverSentOnReconnect() = FirebaseAuthEmulator.runTest {
    withClients("requester" to true) { (requester) ->
      val endpoint =
          checkNotNull(System.getenv("FIRESTORE_EMULATOR_HOST")).parseEmulatorHostAndPort()
      ReceiptConnectionProxy(endpoint).use { connection ->
        withClients("owner" to true, firestoreEndpointOverride = connection.address) { (owner) ->
          val id = owner.app.name
          seedOrder(owner, requester, id, OrderStatus.ACCEPTED)
          val proposal =
              requester.firestore.document("orders/$id/replacementProposals/${documentKey(milk)}")
          // Offline, the Commando starts sending, then leaves the form before it ends.
          owner.firestore.disableNetwork().await()
          connection.disconnect()
          val send =
              async(start = CoroutineStart.UNDISPATCHED) {
                repo(owner).proposeReplacement(id, milk, "Oat milk", 250, photo)
              }
          try {
            withTimeoutOrNull(1500) { send.join() }
            send.cancelAndJoin()
          } finally {
            connection.reconnect()
            owner.firestore.enableNetwork().await()
          }
          withTimeout(10000) { owner.firestore.waitForPendingWrites().await() }
          // Nothing reached the requester, and the Commando can still propose.
          assertFalse(proposal.get(Source.SERVER).await().exists())
          assertEquals(ok, repo(owner).proposeReplacement(id, milk, "Soy milk", 240, photo))
          assertEquals("Soy milk", proposal.get(Source.SERVER).await().getString("name"))
        }
      }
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
      assertPermissionDenied("Commando answer") {
        s.ref(s.owner, "replacementProposals", key).update(answerFields()).await()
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
      assertArrayEquals(photo, (loaded as RepositoryResult.Success).data)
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

  // ---- Proposal events (#656) ----

  @Test
  fun proposalPublishesOneEventThatOnlyTheRequesterReads() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      assertEquals(ok, repo(s.owner).proposeReplacement(s.orderId, milk, "Oat milk", 250, photo))
      val requesterId = s.requester.auth.currentUser!!.uid
      val stored = s.eventRef(s.requester).get(Source.SERVER).await()
      assertEquals(setOf("orderId", "recipientId", "type", "occurredAt"), stored.data?.keys)
      assertEquals(s.orderId, stored.getString("orderId"))
      assertEquals(requesterId, stored.getString("recipientId"))
      assertEquals("REPLACEMENT_PROPOSED", stored.getString("type"))
      val proposedAt = s.storedProposal().getTimestamp("proposedAt")
      assertEquals(proposedAt, stored.getTimestamp("occurredAt"))
      for (client in listOf(s.owner, s.outsider, s.signedOut)) {
        assertPermissionDenied("event read") { s.eventRef(client).get(Source.SERVER).await() }
      }
      val event = (s.requesterInbox() as RepositoryResult.Success).data.single().event
      assertEquals(NotificationEventType.REPLACEMENT_PROPOSED, event.type)
      assertEquals(s.orderId, event.orderId)
      assertEquals(documentKey(milk), event.itemKey)
      assertEquals(stored.id, event.id)
    }
  }

  @Test
  fun proposalAndItsEventAreDeniedWithoutEachOther() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      assertPermissionDenied("proposal without event") {
        s.proposalBatch(s.owner, withEvent = false).commit().await()
      }
      assertPermissionDenied("event alone") { s.eventRef(s.owner).set(s.eventFields()).await() }
      assertPermissionDenied("event with photo only") {
        s.owner.firestore
            .batch()
            .set(s.ref(s.owner, "productPhotos", "REPLACEMENT_${documentKey(milk)}"), photoFields())
            .set(s.eventRef(s.owner), s.eventFields())
            .commit()
            .await()
      }
      val cases =
          listOf(
              "event to the Commando" to
                  s.eventFields("recipientId" to s.owner.auth.currentUser!!.uid),
              "event of another order" to s.eventFields("orderId" to "other"),
              "client occurredAt" to s.eventFields("occurredAt" to Timestamp(0, 0)),
              "extra event field" to s.eventFields("extra" to 1),
          )
      for ((description, fields) in cases) {
        assertPermissionDenied(description) {
          s.proposalBatch(s.owner, withEvent = false)
              .set(s.eventRef(s.owner), fields)
              .commit()
              .await()
        }
      }
      assertPermissionDenied("event of another item") {
        s.proposalBatch(s.owner, withEvent = false)
            .set(s.eventRef(s.owner, documentKey(bread)), s.eventFields())
            .commit()
            .await()
      }
      assertFalse(s.storedProposal().exists())
      // A missing event is unreadable by rule, so its absence shows as an empty inbox.
      assertEquals(RepositoryResult.Success(emptyList<Any>()), s.requesterInbox())
    }
  }

  @Test
  fun proposalForAMissingOrderIsNotFoundAndPublishesNothing() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      // Anyone may read a missing order, so the send reaches the requester lookup and stops there.
      assertEquals(
          denied(OrderError.NotFound),
          repo(s.owner).proposeReplacement("missing-${s.orderId}", milk, "Oat milk", 250, photo),
      )
      assertEquals(RepositoryResult.Success(emptyList<Any>()), s.requesterInbox())
    }
  }

  @Test
  fun eventCannotBeAddedLaterChangedOrDeleted() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      // A proposal stored before the event existed (admin seed) cannot get a late event.
      s.seedProposal()
      assertPermissionDenied("late event") { s.eventRef(s.owner).set(s.eventFields()).await() }
    }
    withOrder(OrderStatus.ACCEPTED) { s ->
      assertEquals(ok, repo(s.owner).proposeReplacement(s.orderId, milk, "Oat milk", 250, photo))
      for (client in listOf(s.owner, s.requester)) {
        assertPermissionDenied("event update") {
          s.eventRef(client).update("recipientId", client.auth.currentUser!!.uid).await()
        }
        assertPermissionDenied("event rewrite") { s.eventRef(client).set(s.eventFields()).await() }
        assertPermissionDenied("event delete") { s.eventRef(client).delete().await() }
      }
      assertEquals(
          s.requester.auth.currentUser!!.uid,
          s.eventRef(s.requester).get(Source.SERVER).await().getString("recipientId"),
      )
    }
  }

  // ---- Answers ----

  @Test
  fun requesterDeclinesOnceAndTheFirstAnswerWins() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      assertEquals(ok, repo(s.owner).proposeReplacement(s.orderId, milk, "Oat milk", 250, photo))
      val declined = RepositoryResult.Success(ReplacementStatus.DECLINED)
      assertEquals(declined, repo(s.requester).respondToReplacement(s.orderId, milk, false))
      val answeredAt = s.storedProposal().getTimestamp("respondedAt")
      assertNotNull(answeredAt)
      assertEquals("DECLINED", s.storedProposal().getString("response"))
      assertEquals(declined, repo(s.requester).respondToReplacement(s.orderId, milk, true))
      assertEquals(declined, repo(s.requester).respondToReplacement(s.orderId, milk, false))
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.owner).respondToReplacement(s.orderId, milk, true),
      )
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.outsider).respondToReplacement(s.orderId, milk, false),
      )
      // Direct writes bypass the repository's read, so only the rules keep an answer final.
      val rewrites =
          mapOf(
              "flip to ACCEPTED" to answerFields("ACCEPTED"),
              "re-send DECLINED" to answerFields("DECLINED"),
              "back to PENDING" to
                  mapOf("response" to "PENDING", "respondedAt" to FieldValue.delete()),
          )
      for ((description, fields) in rewrites) {
        assertPermissionDenied(description) { s.milkProposal(s.requester).update(fields).await() }
      }
      assertEquals("DECLINED", s.storedProposal().getString("response"))
      assertEquals(answeredAt, s.storedProposal().getTimestamp("respondedAt"))
    }
  }

  @Test
  fun onlyTheRequesterAnswersAPendingProposal() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      s.seedProposal(early)
      for (client in listOf(s.owner, s.outsider)) {
        assertEquals(
            denied(OrderError.PermissionDenied),
            repo(client).respondToReplacement(s.orderId, milk, true),
        )
      }
      assertEquals(
          denied(OrderError.NotAuthenticated),
          repo(s.signedOut).respondToReplacement(s.orderId, milk, true),
      )
      for (client in listOf(s.owner, s.outsider, s.signedOut)) {
        assertPermissionDenied("direct answer") {
          s.milkProposal(client).update(answerFields()).await()
        }
      }
      s.assertStoredPending()
      // Still inside the window by server time, so the rules allow it.
      assertEquals(
          RepositoryResult.Success(ReplacementStatus.ACCEPTED),
          repo(s.requester).respondToReplacement(s.orderId, milk, true),
      )
      assertEquals("ACCEPTED", s.storedProposal().getString("response"))
    }
  }

  @Test
  fun acceptingAPricierReplacementLeavesTheOrderUnchanged() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      val order = s.requester.firestore.collection("orders").document(s.orderId)
      val before = order.get(Source.SERVER).await().data
      assertEquals(ok, repo(s.owner).proposeReplacement(s.orderId, milk, "Oat milk", 250, photo))
      assertEquals(
          RepositoryResult.Success(ReplacementStatus.ACCEPTED),
          repo(s.requester).respondToReplacement(s.orderId, milk, true),
      )
      // The price difference is settled at checkout, so items and totalCents stay as ordered.
      assertEquals(before, order.get(Source.SERVER).await().data)
      assertEquals(250L, s.storedProposal().getLong("unitPriceCents"))
    }
  }

  @Test
  fun concurrentAcceptAndDeclineStoreExactlyOneAnswer() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      assertEquals(ok, repo(s.owner).proposeReplacement(s.orderId, milk, "Oat milk", 250, photo))
      val results =
          listOf(true, false)
              .map { accept ->
                async { repo(s.requester).respondToReplacement(s.orderId, milk, accept) }
              }
              .awaitAll()
      val stored = ReplacementStatus.valueOf(checkNotNull(s.storedProposal().getString("response")))
      for (result in results) assertEquals(
          "results=$results",
          RepositoryResult.Success(stored),
          result,
      )
    }
  }

  @Test
  fun expiredProposalIsReportedAndLateAnswersAreRefused() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      s.seedProposal(late)
      assertEquals(
          RepositoryResult.Success(ReplacementStatus.EXPIRED),
          repo(s.requester).respondToReplacement(s.orderId, milk, true),
      )
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.owner).respondToReplacement(s.orderId, milk, true),
      )
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.outsider).respondToReplacement(s.orderId, milk, false),
      )
      // Pins the rules window from above.
      assertPermissionDenied("direct late answer") {
        s.milkProposal(s.requester).update(answerFields()).await()
      }
      s.assertStoredPending()
    }
  }

  @Test
  fun requesterBehindTheServerClockIsDenied() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      s.seedProposal(late)
      val behind = Clock.fixed(Instant.now().minus(late), ZoneOffset.UTC)
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.requester, behind).respondToReplacement(s.orderId, milk, true),
      )
      s.assertStoredPending()
    }
  }

  @Test
  fun requesterAheadOfTheServerClockStillAnswersInTime() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      s.seedProposal(early)
      // Inside the window by server time but past it on this phone: the server decides.
      val ahead = Clock.fixed(Instant.now().plus(window), ZoneOffset.UTC)
      assertEquals(
          RepositoryResult.Success(ReplacementStatus.ACCEPTED),
          repo(s.requester, ahead).respondToReplacement(s.orderId, milk, true),
      )
      assertEquals("ACCEPTED", s.storedProposal().getString("response"))
    }
  }

  @Test
  fun answerIsDeniedOnceTheOrderLeavesAccepted() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      s.seedProposal()
      updateDocumentAsOwner("orders/${s.orderId}", mapOf("status" to "READY_FOR_HANDOFF"))
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.requester).respondToReplacement(s.orderId, milk, true),
      )
      assertPermissionDenied("direct answer") {
        s.milkProposal(s.requester).update(answerFields()).await()
      }
      s.assertStoredPending()
    }
  }

  // Handoff needs a CONFIRMED settlement, which freezes the final amount (#675): a proposal or an
  // answer after it would reach handoff unresolved or uncharged.
  @Test
  fun aSettledOrderTakesNoNewProposalNorAnswer() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      createDocumentAsOwner("orderSettlements", s.orderId, mapOf("status" to "CONFIRMED"))
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.owner).proposeReplacement(s.orderId, milk, "Oat milk", 250, photo),
      )
      assertPermissionDenied("direct proposal") { s.proposalBatch(s.owner).commit().await() }
      assertFalse(s.storedProposal().exists())
    }
    withOrder(OrderStatus.ACCEPTED) { s ->
      s.seedProposal()
      createDocumentAsOwner("orderSettlements", s.orderId, mapOf("status" to "CONFIRMED"))
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.requester).respondToReplacement(s.orderId, milk, true),
      )
      assertPermissionDenied("direct answer") {
        s.milkProposal(s.requester).update(answerFields()).await()
      }
      s.assertStoredPending()
    }
  }

  @Test
  fun missingOrMalformedProposalIsReported() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      assertEquals(
          denied(OrderError.NotFound),
          repo(s.requester).respondToReplacement(s.orderId, bread, true),
      )
      s.seedProposal(Duration.ZERO, "response" to "MAYBE")
      assertEquals(
          denied(OrderError.InvalidData),
          repo(s.requester).respondToReplacement(s.orderId, milk, true),
      )
      assertEquals(
          denied(OrderError.PermissionDenied),
          repo(s.requester).respondToReplacement("no-such-order", milk, true),
      )
    }
  }

  @Test
  fun directAnswerTamperingIsDenied() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      s.seedProposal()
      val tampered =
          mapOf(
              "other fields" to answerFields() + ("name" to "Free item"),
              "price" to mapOf("unitPriceCents" to 1),
              "client respondedAt" to
                  answerFields(respondedAt = Timestamp(Instant.now().epochSecond, 0)),
              "back to pending" to answerFields(response = "PENDING"),
              "expired" to answerFields(response = "EXPIRED"),
              "no respondedAt" to mapOf("response" to "ACCEPTED"),
              "extra field" to answerFields() + ("note" to "x"),
          )
      for ((description, fields) in tampered) {
        assertPermissionDenied(description) { s.milkProposal(s.requester).update(fields).await() }
      }
      for (client in listOf(s.requester, s.owner)) {
        assertPermissionDenied("delete") { s.milkProposal(client).delete().await() }
      }
      s.assertStoredPending()
      assertTrue(s.storedProposal().exists())
    }
  }

  @Test
  fun answerNeedsAVerifiedCampusAccount() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      s.seedProposal()
      assertCampusWriteRequiresEligibility(s.requester) { actor ->
        s.milkProposal(actor).update(answerFields()).await()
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
        assertEquals(invalid, repository.respondToReplacement(orderId, milk, true))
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
        assertEquals(invalid, repository.respondToReplacement(s.orderId, productId, true))
      }
    }
  }
}
