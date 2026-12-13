package com.commando.app.emulator.firestore.security

// AI assistance: OpenAI Codex. Two verified SDK clients and production rules (#667).
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.*
import com.commando.app.data.repository.trips.TripRepositoryFirestore
import com.commando.app.model.*
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OrderDetailsObservationSecurityRulesEmulatorTest {
  @Test
  fun remoteDecisionsAndCancellationReachAnAlreadyOpenRequesterListener() = runBlocking {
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
                    java.util.UUID.randomUUID().toString(),
                    NewTrip(
                        TripLocations.stores.first(),
                        Instant.now().plusSeconds(3600),
                        TripLocations.handoffPoints.first(),
                    ),
                ) as RepositoryResult.Success)
                .data
        fun repo(client: EmulatorClient) =
            OrderRepositoryFirestore({ client.auth.currentUser?.uid }, client.firestore)
        for (decision in OrderDecision.entries) {
          val order =
              (repo(requester)
                      .createOrder(OrderDraft(trip.id, listOf(OrderItem("milk", "Milk", 200, 1))))
                      as RepositoryResult.Success)
                  .data
          coroutineScope {
            val events = repo(requester).observeOrder(order.id).produceIn(this)
            suspend fun await(status: OrderStatus) =
                withTimeout(15000) {
                  events.receiveAsFlow().first {
                    it is RepositoryResult.Success && it.data.status == status
                  }
                }
            try {
              await(OrderStatus.PENDING)
              assertTrue(repo(owner).decideOrder(order.id, decision, 0) is RepositoryResult.Success)
              await(
                  if (decision == OrderDecision.ACCEPT) OrderStatus.ACCEPTED
                  else OrderStatus.REJECTED
              )
              if (decision == OrderDecision.ACCEPT) {
                assertTrue(repo(owner).cancelAcceptedOrder(order.id) is RepositoryResult.Success)
                await(OrderStatus.CANCELLED)
              }
            } finally {
              events.cancel()
            }
          }
          val denied =
              withTimeout(15000) { repo(outsider).observeOrder(order.id).filterNotNull().first() }
          assertEquals(RepositoryResult.Error(OrderError.PermissionDenied), denied)
        }
      }
    }
  }
}
