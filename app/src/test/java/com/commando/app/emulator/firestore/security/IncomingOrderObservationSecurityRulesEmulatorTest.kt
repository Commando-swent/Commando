package com.commando.app.emulator.firestore.security

// AI assistance: OpenAI Codex. Production-rule incoming order observations (#669).
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.*
import com.commando.app.data.repository.trips.TripRepositoryFirestore
import com.commando.app.model.*
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class IncomingOrderObservationSecurityRulesEmulatorTest {
  @Test
  fun ownerObservesNewOrdersAndCancellationButCannotObserveAnotherOwnersTrip() = runBlocking {
    val testThread = coroutineContext
    withContext(Dispatchers.Default) {
      withClients("owner" to true, "requester" to true, "outsider" to true) {
          (owner, requester, outsider) ->
        val trips =
            TripRepositoryFirestore(
                FakeAuthRepository(AuthUser(owner.auth.currentUser!!.uid)),
                owner.firestore,
            )
        val trip =
            (trips.publishTrip(
                    UUID.randomUUID().toString(),
                    NewTrip(
                        TripLocations.stores.first(),
                        Instant.now().plusSeconds(3600),
                        TripLocations.handoffPoints.first(),
                    ),
                ) as RepositoryResult.Success)
                .data
        fun repo(client: EmulatorClient) =
            OrderRepositoryFirestore({ client.auth.currentUser?.uid }, client.firestore)
        coroutineScope {
          val events = repo(owner).observeOrdersForTrip(trip.id).produceIn(this)
          suspend fun next(predicate: (List<Order>) -> Boolean) =
              withTimeout(15000) {
                events.receiveAsFlow().first {
                  it is RepositoryResult.Success && predicate(it.data)
                }
              }
          try {
            next { it.isEmpty() }
            val order =
                (repo(requester)
                        .createOrder(OrderDraft(trip.id, listOf(OrderItem("milk", "Milk", 200, 1))))
                        as RepositoryResult.Success)
                    .data
            next {
              it.size == 1 &&
                  it.single().id == order.id &&
                  it.single().status == OrderStatus.PENDING
            }
            assertTrue(repo(requester).cancelOrder(order.id) is RepositoryResult.Success)
            next { it.size == 1 && it.single().status == OrderStatus.CANCELLED }
            val denied =
                withTimeout(15000) {
                  repo(outsider).observeOrdersForTrip(trip.id).filterNotNull().first()
                }
            assertEquals(RepositoryResult.Error(OrderError.PermissionDenied), denied)
            withContext(testThread) {
              owner.auth.signOut()
              org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            }
            withTimeout(15000) {
              events.receiveAsFlow().first {
                it == RepositoryResult.Error(OrderError.NotAuthenticated)
              }
            }
          } finally {
            events.cancel()
          }
        }
      }
    }
  }
}
