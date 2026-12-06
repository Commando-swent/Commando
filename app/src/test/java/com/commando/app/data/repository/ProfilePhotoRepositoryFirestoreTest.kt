package com.commando.app.data.repository

// AI assistance: Claude Code (#464).
import android.graphics.Bitmap
import com.commando.app.data.cache.FirestoreWriteGate
import com.commando.app.data.repository.profile.ProfilePhotoRepositoryFirestore
import com.commando.app.model.ProfilePhotoSource
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProfilePhotoRepositoryFirestoreTest {
  @Test
  fun saveEncodedWhileSignOutStartsEnqueuesNoWrite() = runTest {
    val firestore = mockk<FirebaseFirestore>(relaxed = true)
    val writes = FirestoreWriteGate()
    // The sign-out purge starts its pending-writes check while the photo is being encoded.
    val encoding =
        object : CoroutineDispatcher() {
          override fun dispatch(context: CoroutineContext, block: Runnable) {
            writes.freeze()
            block.run()
          }
        }
    val repository =
        ProfilePhotoRepositoryFirestore(
            mockk(),
            FakeAuthRepository(AuthUser("alice")),
            { firestore },
            encoding,
            writes,
        )
    val photo = ProfilePhotoSource.Camera(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))
    val failure = runCatching { repository.save("alice", photo) }.exceptionOrNull()
    assertEquals(
        FirebaseFirestoreException.Code.UNAUTHENTICATED,
        (failure as FirebaseFirestoreException).code,
    )
    val document = firestore.collection("profilePhotos").document("alice")
    verify(exactly = 0) { document.set(any()) }
  }

  @Test
  fun saveThroughAnOpenGateWrites() = runTest {
    val firestore = mockk<FirebaseFirestore>(relaxed = true)
    val document = firestore.collection("profilePhotos").document("alice")
    every { document.delete() } returns Tasks.forResult(null)
    val repository =
        ProfilePhotoRepositoryFirestore(
            mockk(),
            FakeAuthRepository(AuthUser("alice")),
            { firestore },
            Dispatchers.Unconfined,
            FirestoreWriteGate(),
        )
    repository.save("alice", null)
    verify(exactly = 1) { document.delete() }
  }
}
