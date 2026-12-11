package com.commando.app.emulator.firestore.security

// AI assistance: OpenAI Codex; trip seeding (#233): Claude Code.
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepositoryFirestore
import com.commando.app.data.repository.trips.TripRepositoryFirestore
import com.commando.app.emulator.auth.FirebaseAuthEmulator.runTest
import com.commando.app.model.*
import com.commando.app.model.authentication.AuthRepositoryFirebase
import com.commando.app.ui.orders.*
import com.google.firebase.auth.FirebaseAuth
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class PersistentRequesterFlowEmulatorTest {
  @Test
  fun saveListDetailsFreshSessionAndAccountIsolation() = runTest {
    Dispatchers.setMain(UnconfinedTestDispatcher())
    val store = ViewModelStore()
    try {
      withClients("requester" to false, "fresh" to false, "owner" to true) { (first, fresh, owner)
        ->
        val email = "orders-${UUID.randomUUID()}@epfl.ch"
        val password = "emulator-password"
        first.auth.signInNewUser(email)
        val auth = AuthRepositoryFirebase(first.auth)
        val uid = auth.currentUser!!.uid
        val ownerTrips =
            TripRepositoryFirestore(AuthRepositoryFirebase(owner.auth), owner.firestore)
        val location = Location("Migros EPFL", 46.52, 6.57)
        val trip =
            (ownerTrips.publishTrip(NewTrip(location, Instant.now().plusSeconds(3600), location))
                    as RepositoryResult.Success)
                .data
        val trips = TripRepositoryFirestore(auth, first.firestore)
        val session =
            SessionOrderViewModel(uid, auth, SavedStateHandle()) {
              OrderRepositoryFirestore(it, first.firestore)
            }
        store.put("session", session)
        assertFalse(session.isDemo)
        val draft = session.draftFor(trip.id)
        draft.addItem(OrderItem("milk", "Milk", 220, 2))
        draft.updateCommission(150)
        // Exercise a real adapter/rules failure before a successful retry of the same draft.
        updateDocumentAsOwner("trips/${trip.id}", mapOf("status" to "CANCELLED"))
        val failed =
            ReviewOrderViewModel(
                session.repository,
                draft,
                intents = OrderIntents(SavedStateHandle(), null),
            )
        store.put("failed", failed)
        failed.submit()
        failed.uiState.first { it.error != null }
        assertEquals(2, draft.draft.value.items.single().quantity)
        updateDocumentAsOwner("trips/${trip.id}", mapOf("status" to "PUBLISHED"))
        val review = failed
        review.submit()
        review.submit()
        val saved = review.uiState.first { it.order != null }.order!!
        assertTrue(draft.draft.value.items.isEmpty())
        assertEquals(150, saved.commissionCents)
        assertEquals(1, (session.repository.getMyOrders() as RepositoryResult.Success).data.size)
        val list = MyOrdersViewModel(session.repository, trips, uid)
        store.put("list", list)
        assertEquals(
            saved,
            (list.uiState.first { it is MyOrdersUiState.Content } as MyOrdersUiState.Content)
                .rows
                .single()
                .order,
        )
        val storedTrip = (trips.getTripById(trip.id) as RepositoryResult.Success).data
        val details = OrderDetailsViewModel(saved.id, session.repository, trips)
        store.put("details", details)
        assertEquals(
            OrderDetailsUiState.Content(saved, storedTrip),
            details.uiState.first { it !is OrderDetailsUiState.Loading },
        )
        store.clear()
        assertEquals(
            RepositoryResult.Error(OrderError.NotAuthenticated),
            session.repository.getMyOrders(),
        )
        // A second FirebaseApp/client has no first-client cache or ViewModel/session state.
        fresh.auth.signInWithEmailAndPassword(email, password).await()
        val reloadedAuth = AuthRepositoryFirebase(fresh.auth)
        val reloaded =
            SessionOrderViewModel(uid, reloadedAuth, SavedStateHandle()) {
              OrderRepositoryFirestore(it, fresh.firestore)
            }
        store.put("newSession", reloaded)
        assertEquals(RepositoryResult.Success(listOf(saved)), reloaded.repository.getMyOrders())
        assertEquals(RepositoryResult.Success(saved), reloaded.repository.getOrderById(saved.id))
        fresh.auth.signOut()
        val otherUid = fresh.auth.signInAnonymously().await().user!!.uid
        val tokenReady = CompletableDeferred<Unit>()
        val tokenListener = FirebaseAuth.IdTokenListener { tokenAuth: FirebaseAuth ->
          if (tokenAuth.currentUser?.uid == otherUid) tokenReady.complete(Unit)
        }
        fresh.auth.addIdTokenListener(tokenListener)
        try {
          tokenReady.await()
        } finally {
          fresh.auth.removeIdTokenListener(tokenListener)
        }
        assertEquals(
            RepositoryResult.Error(OrderError.NotAuthenticated),
            reloaded.repository.getMyOrders(),
        )
        val other =
            SessionOrderViewModel(otherUid, reloadedAuth, SavedStateHandle()) {
              OrderRepositoryFirestore(it, fresh.firestore)
            }
        store.put("other", other)
        assertEquals(RepositoryResult.Success(emptyList<Order>()), other.repository.getMyOrders())
        assertEquals(
            RepositoryResult.Error(OrderError.PermissionDenied),
            other.repository.getOrderById(saved.id),
        )
      }
    } finally {
      store.clear()
      Dispatchers.resetMain()
    }
  }
}
