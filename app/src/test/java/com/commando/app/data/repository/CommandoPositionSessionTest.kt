package com.commando.app.data.repository

// AI assistance: OpenAI Codex.
// AI assistance: Claude Code for the offline-safe position write test (#463).
import com.commando.app.data.repository.location.CommandoPositionRepositoryFirestore
import com.commando.app.data.repository.location.PositionUnavailableException
import com.commando.app.model.CommandoPosition
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Transaction
import io.mockk.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test

/** Reject invalid identities and inputs before any position write or listener registration. */
class CommandoPositionSessionTest {
  private val firestore = mockk<FirebaseFirestore>()
  private val auth = mockk<FirebaseAuth>()
  private var identity: String? = "owner"
  private var authenticated: FirebaseUser? = mockk { every { uid } returns "owner" }
  private val now = Instant.parse("2026-11-09T12:00:00Z")
  private val fix = CommandoPosition(46.52, 6.56, 30.0, now)
  private val repo =
      CommandoPositionRepositoryFirestore(
          { identity },
          firestore,
          Clock.fixed(now, ZoneOffset.UTC),
      )

  @Before
  fun setUp() {
    mockkStatic(FirebaseAuth::class)
    every { firestore.app } returns mockk()
    every { FirebaseAuth.getInstance(any()) } returns auth
    every { auth.currentUser } answers { authenticated }
  }

  @After fun tearDown() = unmockkAll()

  @Test
  fun invalidOrMismatchedIdentityCannotReadWriteOrDelete() = runTest {
    for (uid in listOf(null, "", "a/b", "different")) {
      identity = uid
      expect<SecurityException> { repo.publish("trip", fix) }
      expect<SecurityException> { repo.stopSharing() }
      expect<SecurityException> { repo.observe("owner").first() }
    }
    identity = "owner"
    authenticated = null
    expect<SecurityException> { repo.publish("trip", fix) }
    verify(exactly = 0) { firestore.collection(any()) }
  }

  @Test
  fun invalidReferencesAndExpiredFixesDoNotReachFirestore() = runTest {
    expect<IllegalArgumentException> { repo.publish("a/b", fix) }
    expect<IllegalArgumentException> {
      repo.publish("trip", fix.copy(capturedAt = now.minusSeconds(120)))
    }
    expect<IllegalArgumentException> { repo.observe("a/b").first() }
    expect<IllegalArgumentException> { repo.observe("owner", "a/b").first() }
    verify(exactly = 0) { firestore.collection(any()) }
  }

  @Test
  fun publishWritesInATransactionThatCannotBeQueuedOffline() = runTest {
    val positions = mockk<CollectionReference>()
    val position = mockk<DocumentReference>()
    val consent = mockk<DocumentReference>()
    val transaction = mockk<Transaction>(relaxed = true)
    every { firestore.collection("commandoPositions") } returns positions
    every { positions.document("owner") } returns position
    every { position.collection("discovery").document("consent") } returns consent
    every { firestore.runTransaction(any<Transaction.Function<Any>>()) } answers
        {
          Tasks.forResult(firstArg<Transaction.Function<Any>>().apply(transaction))
        }

    repo.publish("trip", fix)

    verify { transaction.set(position, match<Map<String, Any?>> { it["latitude"] == 46.52 }) }
    verify { transaction.set(consent, match<Map<String, Any?>> { it["enabled"] == false }) }
    verify(exactly = 0) { firestore.batch() }

    // Offline is a domain error the ViewModel can retry; other failures keep their Firebase type.
    fun failWith(code: FirebaseFirestoreException.Code) =
        every { firestore.runTransaction(any<Transaction.Function<Any>>()) } returns
            Tasks.forException(FirebaseFirestoreException(code.name, code))
    failWith(FirebaseFirestoreException.Code.UNAVAILABLE)
    expect<PositionUnavailableException> { repo.publish("trip", fix) }
    failWith(FirebaseFirestoreException.Code.DEADLINE_EXCEEDED)
    expect<PositionUnavailableException> { repo.publish("trip", fix) }
    failWith(FirebaseFirestoreException.Code.PERMISSION_DENIED)
    expect<FirebaseFirestoreException> { repo.publish("trip", fix) }
  }

  private suspend inline fun <reified T : Throwable> expect(action: () -> Unit) {
    try {
      action()
      org.junit.Assert.fail("Expected ${T::class.simpleName}")
    } catch (error: Throwable) {
      if (error !is T) throw error
    }
  }
}
