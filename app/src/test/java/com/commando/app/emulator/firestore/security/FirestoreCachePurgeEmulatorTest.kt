package com.commando.app.emulator.firestore.security

// AI assistance: Claude Code (#464, #542).
import android.content.Context
import com.commando.app.data.cache.FirestoreCachePurger
import com.commando.app.data.cache.FirestoreWriteGate
import com.commando.app.data.repository.ProfilePhotoRepositoryFirestore
import com.commando.app.data.repository.parseEmulatorHostAndPort
import com.commando.app.emulator.auth.FirebaseAuthEmulator.runTest
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.PersistentCacheSettings
import com.google.firebase.firestore.Source
import java.util.UUID
import kotlinx.coroutines.tasks.await
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Uses the app's on-disk cache, unlike the other emulator clients, so the purge is observable.
 * [runTest] drains the main looper, where Firebase Auth delivers its callbacks.
 */
@RunWith(RobolectricTestRunner::class)
class FirestoreCachePurgeEmulatorTest {
  private lateinit var app: FirebaseApp
  private lateinit var auth: FirebaseAuth
  private val writes = FirestoreWriteGate()
  private val purger =
      FirestoreCachePurger(
          { firestore() },
          RuntimeEnvironment.getApplication()
              .getSharedPreferences("purge", Context.MODE_PRIVATE)
              .also { FirestoreCachePurger.startTracking(it, freshInstall = true) },
          destructivePurgeEnabled =
              true, // Exercise dormant machinery explicitly, not production policy.
          writes = writes,
      )

  @Before
  fun setUp() {
    val (host, port) = endpoint("FIREBASE_AUTH_EMULATOR_HOST")
    val options =
        FirebaseOptions.Builder()
            .setApplicationId("1:123456789:android:cache-purge-test")
            .setApiKey("fake-api-key")
            .setProjectId("demo-commando")
            .build()
    app =
        FirebaseApp.initializeApp(
            RuntimeEnvironment.getApplication(),
            options,
            "cache-purge-${UUID.randomUUID()}",
        )
    auth = FirebaseAuth.getInstance(app)
    auth.useEmulator(host, port)
  }

  @After
  fun tearDown() = runTest {
    if (!::app.isInitialized) return@runTest
    firestore().terminate().await()
    firestore().clearPersistence().await()
    app.delete()
  }

  /** Configures each new instance like production, with a persistent cache, on the emulator. */
  private fun firestore(): FirebaseFirestore {
    val firestore = FirebaseFirestore.getInstance(app)
    runCatching {
      firestore.firestoreSettings =
          FirebaseFirestoreSettings.Builder()
              .setLocalCacheSettings(PersistentCacheSettings.newBuilder().build())
              .build()
      val (host, port) = endpoint("FIRESTORE_EMULATOR_HOST")
      firestore.useEmulator(host, port)
    } // Fails once this instance has started: it is then already configured.
    return firestore
  }

  private fun photo(uid: String) = firestore().collection("profilePhotos").document(uid)

  private fun DocumentReference.writePhoto() =
      set(
          mapOf(
              "photo" to Blob.fromBytes(byteArrayOf(1)),
              "updatedAt" to FieldValue.serverTimestamp(),
          )
      )

  @Test
  fun productionDefaultKeepsThePersistentCacheAndTheInstance() = runTest {
    val alice = checkNotNull(auth.signInAnonymously().await().user).uid
    photo(alice).writePhoto().await()
    val previous = firestore()
    val preferences =
        RuntimeEnvironment.getApplication()
            .getSharedPreferences("production-purge", Context.MODE_PRIVATE)
    FirestoreCachePurger.startTracking(preferences, freshInstall = true)
    val disabled = FirestoreCachePurger(::firestore, preferences)
    assertTrue(disabled.track(alice))
    assertTrue(
        disabled.signOut(alice) {
          auth.signOut()
          true
        }
    )
    assertSame(previous, firestore())
    assertTrue(photo(alice).get(Source.CACHE).await().exists())
    val bob = checkNotNull(auth.signInAnonymously().await().user).uid
    assertTrue(disabled.track(bob))
    assertTrue(
        disabled.signOut(bob) {
          auth.signOut()
          true
        }
    )
    assertSame(previous, firestore())
  }

  @Test
  fun signOutPurgesThePreviousAccountsDocuments() = runTest {
    val alice = checkNotNull(auth.signInAnonymously().await().user).uid
    photo(alice).writePhoto().await()
    photo(alice).get(Source.SERVER).await()
    assertTrue(photo(alice).get(Source.CACHE).await().exists())
    val previous = firestore()
    assertTrue(purger.track(alice))
    // Created before the purge, like the activity's repository kept across accounts.
    val identity = FakeAuthRepository()
    val resolver = app.applicationContext.contentResolver
    val photos = ProfilePhotoRepositoryFirestore(resolver, identity, ::firestore)

    assertTrue(
        purger.signOut(alice) {
          auth.signOut()
          true
        }
    )

    assertNotSame(previous, firestore())
    val bob = checkNotNull(auth.signInAnonymously().await().user).uid
    identity.signInWithEmailResult = Result.success(AuthUser(bob))
    identity.signInWithEmail("", "")
    firestore().disableNetwork().await()
    val cached = runCatching { photo(alice).get(Source.CACHE).await() }.exceptionOrNull()
    assertEquals(
        FirebaseFirestoreException.Code.UNAVAILABLE,
        (cached as FirebaseFirestoreException).code,
    )
    // The repository kept across accounts reads through the new instance.
    firestore().enableNetwork().await()
    assertNull(photos.load(bob))
  }

  @Test
  fun pendingWritesSkipThePurgeEvenForTheNextAccountAndReachTheServerLater() = runTest {
    val email = "purge-${UUID.randomUUID()}@example.com"
    val alice =
        checkNotNull(auth.createUserWithEmailAndPassword(email, "password").await().user).uid
    purger.track(alice)
    val previous = firestore()
    previous.disableNetwork().await()
    photo(alice).writePhoto() // Stays pending while offline.

    assertTrue(
        purger.signOut(alice) {
          auth.signOut()
          true
        }
    )

    assertSame(previous, firestore())
    // Bob's queue is empty, but Alice's write is still on disk: his sign-out must not purge.
    previous.enableNetwork().await()
    val bob = checkNotNull(auth.signInAnonymously().await().user).uid
    assertTrue(purger.track(bob))
    assertTrue(
        purger.signOut(bob) {
          auth.signOut()
          true
        }
    )
    assertSame(previous, firestore())
    // The write survives on disk, even in a new instance, until its account comes back online.
    previous.terminate().await()
    auth.signInWithEmailAndPassword(email, "password").await()
    firestore().waitForPendingWrites().await()
    assertNotNull(photo(alice).get(Source.SERVER).await().getBlob("photo"))
    // Once Alice's own check passes, no stale Bob marker may prevent the enabled test purge.
    val drained = firestore()
    assertTrue(
        purger.signOut(alice) {
          auth.signOut()
          true
        }
    )
    assertNotSame(drained, firestore())
  }

  @Test
  fun writeHandedOffBeforeTheFreezeBlocksThePurgeAndOneAfterIsRefused() = runTest {
    val email = "gate-${UUID.randomUUID()}@example.com"
    val alice =
        checkNotNull(auth.createUserWithEmailAndPassword(email, "password").await().user).uid
    purger.track(alice)
    val previous = firestore()
    previous.disableNetwork().await()
    // The real SDK queues the write before set() returns, so the check that follows counts it.
    writes.enqueue { photo(alice).writePhoto() }
    var late: Throwable? = null
    assertTrue(
        purger.signOut(alice) {
          late = runCatching { writes.enqueue { photo(alice).delete() } }.exceptionOrNull()
          auth.signOut()
          true
        }
    )
    assertEquals(
        FirebaseFirestoreException.Code.UNAUTHENTICATED,
        (late as FirebaseFirestoreException).code,
    )
    assertSame(previous, firestore()) // Not purged: the early write is still on disk.
    previous.terminate().await()
    auth.signInWithEmailAndPassword(email, "password").await()
    firestore().waitForPendingWrites().await()
    assertNotNull(photo(alice).get(Source.SERVER).await().getBlob("photo"))
  }

  private fun endpoint(variable: String): Pair<String, Int> {
    val address = System.getenv(variable)
    assumeTrue("Start the Firestore and Auth emulators", !address.isNullOrBlank())
    return checkNotNull(address).parseEmulatorHostAndPort()
  }
}
