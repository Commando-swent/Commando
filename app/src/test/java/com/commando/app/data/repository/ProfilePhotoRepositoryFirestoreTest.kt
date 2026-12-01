package com.commando.app.data.repository

// AI assistance: Claude Code (#464).
import android.graphics.Bitmap
import com.commando.app.model.ProfilePhotoSource
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import com.google.firebase.firestore.FirebaseFirestore
import io.mockk.mockk
import io.mockk.verify
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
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
    var signingOut = false
    // The sign-out purge starts its pending-writes check while the photo is being encoded.
    val encoding =
        object : CoroutineDispatcher() {
          override fun dispatch(context: CoroutineContext, block: Runnable) {
            signingOut = true
            block.run()
          }
        }
    val repository =
        ProfilePhotoRepositoryFirestore(
            mockk(),
            FakeAuthRepository(AuthUser("alice")),
            { firestore },
            encoding,
        ) {
          !signingOut
        }
    val photo = ProfilePhotoSource.Camera(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))
    val failure = runCatching { repository.save("alice", photo) }.exceptionOrNull()
    assertTrue(failure is IllegalStateException)
    verify(exactly = 0) { firestore.collection(any()) }
  }
}
