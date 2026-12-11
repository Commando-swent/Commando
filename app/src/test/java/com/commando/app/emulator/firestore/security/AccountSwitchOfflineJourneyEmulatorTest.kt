package com.commando.app.emulator.firestore.security

// AI assistance: Claude Code (independent tests, #622).
import android.content.Context
import com.commando.app.data.cache.FirestoreCachePurger
import com.commando.app.data.cache.FirestoreWriteGate
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.CommandoPositionRepositoryFirestore
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.ShoppingChecklistRepositoryFirestore
import com.commando.app.data.repository.trips.TripRepositoryFirestore
import com.commando.app.emulator.auth.FirebaseAuthEmulator.runTest
import com.commando.app.model.*
import com.commando.app.model.authentication.AuthRepositoryFirebase
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.PersistentCacheSettings
import com.google.firebase.firestore.Source
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Account A goes offline, signs out, account B signs in on the same phone, then the phone
 * reconnects. One [FirebaseApp] with an on-disk cache models the shared phone.
 *
 * Network simulation: only Firestore is cut, with [FirebaseFirestore.disableNetwork]; the Auth
 * emulator stays reachable so B can really sign in. This separation is deliberate. It does not
 * block transactions (docs/offline-writes.md), so none is run while "offline": the position is
 * published online, and only a queued write, Alice's position stop, is made offline.
 */
@RunWith(RobolectricTestRunner::class)
class AccountSwitchOfflineJourneyEmulatorTest {
  private lateinit var app: FirebaseApp
  private lateinit var auth: FirebaseAuth
  private val writes = FirestoreWriteGate()
  private val purger =
      FirestoreCachePurger(
          { firestore() },
          RuntimeEnvironment.getApplication()
              .getSharedPreferences("journey", Context.MODE_PRIVATE)
              .also { FirestoreCachePurger.startTracking(it, freshInstall = true) },
          writes = writes,
      )

  @Before
  fun setUp() {
    val (host, port) = endpoint("FIREBASE_AUTH_EMULATOR_HOST")
    endpoint("FIRESTORE_EMULATOR_HOST")
    val options =
        FirebaseOptions.Builder()
            .setApplicationId("1:123456789:android:account-switch-test")
            .setApiKey("fake-api-key")
            .setProjectId("demo-commando")
            .build()
    app =
        FirebaseApp.initializeApp(
            RuntimeEnvironment.getApplication(),
            options,
            "account-switch-${UUID.randomUUID()}",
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

  /** Session-bound identity, like `SessionOrderViewModel.currentUserId`. */
  private fun identity(uid: String): () -> String? = { auth.currentUser?.uid?.takeIf { it == uid } }

  private fun trips(uid: String) =
      TripRepositoryFirestore(AuthRepositoryFirebase(auth), firestore(), identity(uid))

  private fun checklist(uid: String) =
      ShoppingChecklistRepositoryFirestore(identity(uid), firestore())

  private fun positions(uid: String) =
      CommandoPositionRepositoryFirestore(identity(uid), firestore(), writes = writes)

  @Test
  fun offlineSignOutThenAnotherAccountReconnectsWithoutLeakingOrSendingTheFirstAccountsData() =
      runTest {
        // 1. Alice, online: a trip confirmed by the server and a position.
        val aliceEmail = "alice-${UUID.randomUUID()}@epfl.ch"
        val alice = auth.signInNewUser(aliceEmail)
        assertTrue(purger.track(alice))
        val migros = Location("Migros EPFL", 46.52, 6.57)
        val published =
            trips(alice).publishTrip(NewTrip(migros, Instant.now().plusSeconds(3600), migros))
        val trip = (published as RepositoryResult.Success).data
        val mine = (trips(alice).getMyTrips() as RepositoryResult.Success).data
        assertEquals(listOf(trip.id), mine.map { it.id })
        val alicePosition = CommandoPosition(46.5191, 6.5668, 10.0, Instant.now())
        positions(alice).publish(trip.id, alicePosition)

        // 2. Offline: the stop is a batch queued on purpose; its await never completes.
        val shared = firestore()
        shared.disableNetwork().await()
        val stop = async(start = CoroutineStart.UNDISPATCHED) { positions(alice).stopSharing() }

        // 3. Sign-out like the app. Offline the pending-write check fails: no physical purge.
        assertTrue(
            purger.signOut(alice) {
              auth.signOut()
              true
            }
        )
        assertSame(shared, firestore())
        stop.cancel() // Says nothing about the SDK write, which stays queued for Alice.

        // 4. Bob signs in on the same phone. Still offline, Alice's trip is on the shared disk
        // cache, but Bob's repositories read only the server and return no data.
        val bob = auth.signInNewUser()
        assertTrue(purger.track(bob))
        assertTrue(shared.document("trips/${trip.id}").get(Source.CACHE).await().exists())
        assertTrue(trips(bob).getTripById(trip.id) is RepositoryResult.Error)
        assertTrue(trips(bob).getMyTrips() is RepositoryResult.Error)
        assertTrue(checklist(bob).getChecklist(trip.id, emptyList()) is RepositoryResult.Error)

        // 5. The phone reconnects: the server refuses Alice's private data to Bob.
        shared.enableNetwork().await()
        val bobTrips = (trips(bob).getMyTrips() as RepositoryResult.Success).data
        assertTrue(bobTrips.none { it.id == trip.id || it.ownerId == alice })
        assertEquals(
            RepositoryResult.Error(OrderError.PermissionDenied),
            checklist(bob).getChecklist(trip.id, emptyList()),
        )
        val seen = mutableListOf<CommandoPosition?>()
        val refused = runCatching {
          withTimeout(10_000) { positions(bob).observe(alice, null).collect { seen += it } }
        }
            .exceptionOrNull()
        assertEquals(
            FirebaseFirestoreException.Code.PERMISSION_DENIED,
            (refused as FirebaseFirestoreException).code,
        )
        assertTrue(seen.all { it == null })

        // 6. Bob's queue drained; Alice's stop was not sent during his session.
        shared.waitForPendingWrites().await()
        withClients("probe" to false) { (probe) ->
          probe.auth.signInWithEmailAndPassword(aliceEmail, "emulator-password").await()
          val onServer =
              probe.firestore.document("commandoPositions/$alice").get(Source.SERVER).await()
          assertTrue(onServer.exists())
        }
        assertTrue(
            purger.signOut(bob) {
              auth.signOut()
              true
            }
        )
        assertSame(shared, firestore()) // Alice's write is still on disk: no purge.

        // 7. Alice comes back: her held stop reaches the server under her account.
        shared.terminate().await()
        auth.signInWithEmailAndPassword(aliceEmail, "emulator-password").await()
        firestore().waitForPendingWrites().await()
        assertFalse(
            firestore().document("commandoPositions/$alice").get(Source.SERVER).await().exists()
        )
      }

  private fun endpoint(variable: String): Pair<String, Int> {
    val address = System.getenv(variable)
    assumeTrue("Start the Firestore and Auth emulators", !address.isNullOrBlank())
    return checkNotNull(address).parseEmulatorHostAndPort()
  }
}
