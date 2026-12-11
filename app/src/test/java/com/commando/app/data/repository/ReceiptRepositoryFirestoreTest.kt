package com.commando.app.data.repository

// AI assistance: OpenAI Codex (receipt transaction admission and session regressions).

import com.commando.app.data.cache.FirestoreWriteGate
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.MAX_RECEIPT_ORDERS
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.ReceiptRepositoryFirestore
import com.commando.app.model.MAX_PRODUCT_PHOTO_BYTES
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.firebase.Timestamp
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SnapshotMetadata
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Input validation and sign-out admission without touching a Firebase instance. */
class ReceiptRepositoryFirestoreTest {
  private val validReceipt =
      mapOf<String, Any?>(
          "tripId" to "trip",
          "photo" to Blob.fromBytes(byteArrayOf(1)),
          "updatedAt" to Timestamp(0, 0),
      )

  private fun storedReceipt(fields: Map<String, Any?>?): ReceiptRepositoryFirestore {
    val database = mockk<FirebaseFirestore>(relaxed = true)
    val snapshot = mockk<DocumentSnapshot>()
    with(snapshot) {
      every { exists() } returns true
      every { data } returns fields
      every { getBlob("photo") } returns (fields?.get("photo") as? Blob)
      every { getString("tripId") } returns (fields?.get("tripId") as? String)
      every { snapshot.get("updatedAt") } returns fields?.get("updatedAt")
      every { metadata } returns
          mockk<SnapshotMetadata> {
            every { isFromCache } returns false
            every { hasPendingWrites() } returns false
          }
    }
    every {
      database
          .collection("orders")
          .document("order")
          .collection("receipts")
          .document("current")
          .get(Source.SERVER)
    } returns Tasks.forResult(snapshot)
    return ReceiptRepositoryFirestore({ "owner" }, { database })
  }

  @Test
  fun malformedStoredReceiptFieldsFailClosed() = runTest {
    val bad =
        listOf(
            null,
            validReceipt + ("extra" to true),
            validReceipt - "photo",
            validReceipt + ("tripId" to null),
            validReceipt + ("tripId" to ""),
            validReceipt + ("tripId" to "bad/id"),
            validReceipt + ("updatedAt" to "local"),
            validReceipt + ("photo" to null),
            validReceipt + ("photo" to Blob.fromBytes(byteArrayOf())),
            validReceipt + ("photo" to Blob.fromBytes(ByteArray(MAX_PRODUCT_PHOTO_BYTES + 1))),
        )
    for (fields in bad) assertEquals(
        RepositoryResult.Error(OrderError.InvalidData),
        storedReceipt(fields).load("order"),
    )
  }

  @Test
  fun changingAccountBeforeWriteAdmissionDoesNotCommit() = runTest {
    var user: String? = "owner"
    val database = mockk<FirebaseFirestore>(relaxed = true)
    val repositoryDatabase = {
      user = "other"
      database
    }
    val repository = ReceiptRepositoryFirestore({ user }, repositoryDatabase, FirestoreWriteGate())
    assertEquals(
        RepositoryResult.Error(OrderError.NotAuthenticated),
        repository.save("trip", listOf("order"), byteArrayOf(1)),
    )
    verify(exactly = 0) { database.runTransaction(any<Transaction.Function<Unit>>()) }
  }

  @Test
  fun blankIdentityNeverReadsReceiptData() = runTest {
    val repository = ReceiptRepositoryFirestore({ " " }, { error("Unexpected database access") })
    assertEquals(RepositoryResult.Error(OrderError.NotAuthenticated), repository.load("order"))
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun pendingWriteCannotPublishSuccessAfterTheAccountChanges() = runTest {
    val database = mockk<FirebaseFirestore>(relaxed = true)
    val confirmation = TaskCompletionSource<Unit>()
    every { database.runTransaction(any<Transaction.Function<Unit>>()) } returns confirmation.task
    var user: String? = "owner"
    val repository = ReceiptRepositoryFirestore({ user }, { database }, FirestoreWriteGate())
    val pending = async { repository.save("trip", listOf("order"), byteArrayOf(1)) }
    runCurrent()
    assertEquals(false, pending.isCompleted)
    user = "other"
    confirmation.setResult(Unit)
    assertEquals(RepositoryResult.Error(OrderError.NotAuthenticated), pending.await())
  }

  @Test
  fun endedSessionNeverResolvesFirestore() = runTest {
    val repository = ReceiptRepositoryFirestore({ null }, { error("Unexpected database access") })
    val ended = RepositoryResult.Error(OrderError.NotAuthenticated)
    assertEquals(ended, repository.load("order"))
    assertEquals(ended, repository.save("trip", listOf("order"), byteArrayOf(1)))
  }

  @Test
  fun malformedTargetsAndPhotoSizesNeverResolveFirestore() = runTest {
    val repository =
        ReceiptRepositoryFirestore({ "owner" }, { error("Unexpected database access") })
    val invalid = RepositoryResult.Error(OrderError.InvalidData)
    assertEquals(invalid, repository.load("bad/id"))
    for (ids in
        listOf(
            emptyList(),
            listOf("bad/id"),
            listOf("same", "same"),
            List(MAX_RECEIPT_ORDERS + 1) { "order-$it" },
        )) {
      assertEquals(invalid, repository.save("trip", ids, byteArrayOf(1)))
    }
    for (bytes in listOf(ByteArray(0), ByteArray(MAX_PRODUCT_PHOTO_BYTES + 1))) {
      assertEquals(invalid, repository.save("trip", listOf("order"), bytes))
    }
    assertEquals(invalid, repository.save("bad/trip", listOf("order"), byteArrayOf(1)))
  }

  @Test
  fun signOutFreezePreventsStartingTheReceiptTransaction() = runTest {
    val database = mockk<FirebaseFirestore>(relaxed = true)
    val gate = FirestoreWriteGate().apply { freeze() }
    val repository = ReceiptRepositoryFirestore({ "owner" }, { database }, gate)
    assertEquals(
        RepositoryResult.Error(OrderError.NotAuthenticated),
        repository.save("trip", listOf("order"), byteArrayOf(1)),
    )
    verify(exactly = 0) { database.runTransaction(any<Transaction.Function<Unit>>()) }
  }

  @Test
  fun changingAccountDuringTransactionReadStagesNoReceipt() = runTest {
    var user: String? = "owner"
    val database = mockk<FirebaseFirestore>(relaxed = true)
    val transaction = mockk<Transaction>(relaxed = true)
    every { transaction.get(any()) } answers
        {
          user = "other"
          mockk(relaxed = true)
        }
    configureTransaction(database, transaction)
    val repository = ReceiptRepositoryFirestore({ user }, { database }, FirestoreWriteGate())
    assertEquals(
        RepositoryResult.Error(OrderError.NotAuthenticated),
        repository.save("trip", listOf("order"), byteArrayOf(1)),
    )
    verify(exactly = 0) { transaction.set(any(), any<Any>()) }
  }

  @Test
  fun signOutFreezeDuringTransactionReadStagesNoReceipt() = runTest {
    val database = mockk<FirebaseFirestore>(relaxed = true)
    val transaction = mockk<Transaction>(relaxed = true)
    val gate = FirestoreWriteGate()
    every { transaction.get(any()) } answers
        {
          gate.freeze()
          mockk(relaxed = true)
        }
    configureTransaction(database, transaction)
    val repository = ReceiptRepositoryFirestore({ "owner" }, { database }, gate)
    assertEquals(
        RepositoryResult.Error(OrderError.NotAuthenticated),
        repository.save("trip", listOf("order"), byteArrayOf(1)),
    )
    verify(exactly = 0) { transaction.set(any(), any<Any>()) }
  }

  private fun configureTransaction(database: FirebaseFirestore, transaction: Transaction) {
    every { database.runTransaction(any<Transaction.Function<Unit>>()) } answers
        {
          val callback = firstArg<Transaction.Function<Unit>>()
          try {
            Tasks.forResult(callback.apply(transaction))
          } catch (failure: Exception) {
            Tasks.forException(failure)
          }
        }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun cancelledUploadCannotStageWritesInALaterTransactionCallback() = runTest {
    val database = mockk<FirebaseFirestore>(relaxed = true)
    val transaction = mockk<Transaction>(relaxed = true)
    val confirmation = TaskCompletionSource<Unit>()
    lateinit var callback: Transaction.Function<Unit>
    every { database.runTransaction(any<Transaction.Function<Unit>>()) } answers
        {
          callback = firstArg()
          confirmation.task
        }
    val repository = ReceiptRepositoryFirestore({ "owner" }, { database }, FirestoreWriteGate())
    val upload = async { repository.save("trip", listOf("order"), byteArrayOf(1)) }
    runCurrent()
    upload.cancelAndJoin()
    assertThrows(CancellationException::class.java) { callback.apply(transaction) }
    verify(exactly = 0) { transaction.get(any()) }
    verify(exactly = 0) { transaction.set(any(), any<Any>()) }
  }
}
