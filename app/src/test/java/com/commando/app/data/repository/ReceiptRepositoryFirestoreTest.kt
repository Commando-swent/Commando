package com.commando.app.data.repository

import com.commando.app.data.cache.FirestoreWriteGate
import com.commando.app.model.MAX_PRODUCT_PHOTO_BYTES
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.WriteBatch
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Input validation and sign-out admission without touching a Firebase instance. */
class ReceiptRepositoryFirestoreTest {
  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun pendingWriteCannotPublishSuccessAfterTheAccountChanges() = runTest {
    val database = mockk<FirebaseFirestore>(relaxed = true)
    val batch = mockk<WriteBatch>(relaxed = true)
    val confirmation = TaskCompletionSource<Void>()
    every { database.batch() } returns batch
    every { batch.commit() } returns confirmation.task
    var user: String? = "owner"
    val repository = ReceiptRepositoryFirestore({ user }, { database }, FirestoreWriteGate())
    val pending = async { repository.save("trip", listOf("order"), byteArrayOf(1)) }
    runCurrent()
    assertEquals(false, pending.isCompleted)
    user = "other"
    confirmation.setResult(null)
    assertEquals(OrderResult.Error(OrderError.NotAuthenticated), pending.await())
  }

  @Test
  fun endedSessionNeverResolvesFirestore() = runTest {
    val repository = ReceiptRepositoryFirestore({ null }, { error("Unexpected database access") })
    val ended = OrderResult.Error(OrderError.NotAuthenticated)
    assertEquals(ended, repository.load("order"))
    assertEquals(ended, repository.save("trip", listOf("order"), byteArrayOf(1)))
  }

  @Test
  fun malformedTargetsAndPhotoSizesNeverResolveFirestore() = runTest {
    val repository =
        ReceiptRepositoryFirestore({ "owner" }, { error("Unexpected database access") })
    val invalid = OrderResult.Error(OrderError.InvalidData)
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
  fun signOutFreezePreventsHandingTheReceiptBatchToFirestore() = runTest {
    val database = mockk<FirebaseFirestore>(relaxed = true)
    val batch = mockk<WriteBatch>(relaxed = true)
    every { database.batch() } returns batch
    val gate = FirestoreWriteGate().apply { freeze() }
    val repository = ReceiptRepositoryFirestore({ "owner" }, { database }, gate)
    assertEquals(
        OrderResult.Error(OrderError.NotAuthenticated),
        repository.save("trip", listOf("order"), byteArrayOf(1)),
    )
    verify(exactly = 0) { batch.commit() }
  }
}
