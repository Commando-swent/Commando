package com.commando.app.ui.navigation

// AI assistance: Claude Code moved the session dependency wiring out of CommandoApp (#322) and
// added the session cache (#428) and the session-bound trips (#463).
// AI assistance: Claude Code (#546); OpenAI Codex (review fixes).
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import com.commando.app.data.cache.SessionCache
import com.commando.app.data.repository.location.CommandoPositionRepository
import com.commando.app.data.repository.location.CommandoPositionRepositoryFirestore
import com.commando.app.data.repository.notifications.NotificationRepository
import com.commando.app.data.repository.notifications.NotificationRepositoryFirestore
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderRepositoryFirestore
import com.commando.app.data.repository.orders.ShoppingChecklistRepository
import com.commando.app.data.repository.orders.ShoppingChecklistRepositoryFirestore
import com.commando.app.data.repository.profile.PublicProfileRepository
import com.commando.app.data.repository.profile.PublicProfileRepositoryFirestore
import com.commando.app.data.repository.profile.UsualDeliveryLocationRepository
import com.commando.app.data.repository.profile.UsualDeliveryLocationRepositoryLocal
import com.commando.app.data.repository.trips.SavedTripSearchRepository
import com.commando.app.data.repository.trips.SavedTripSearchRepositoryLocal
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.data.repository.trips.TripRepositoryFirestore
import com.commando.app.model.authentication.AuthRepository
import com.commando.app.ui.orders.SessionOrderViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The repositories of one signed-in account, all bound to the same session identity. */
internal class SessionDependencies(
    val trips: TripRepository,
    val orders: SessionOrderViewModel,
    val checklists: ShoppingChecklistRepository,
    val savedSearches: SavedTripSearchRepository,
    val notifications: Lazy<NotificationRepository>,
    val positions: Lazy<CommandoPositionRepository>,
    val publicProfiles: Lazy<PublicProfileRepository>,
    val cache: SessionCache,
    val usualLocation: UsualDeliveryLocationRepository,
)

/** Private preferences holding each account's unsettled order intents (#728). */
private const val ORDER_INTENTS = "orderIntents"

/**
 * Creates the signed-in account's repositories in the calling App entry, which is keyed by account,
 * so they are discarded on sign-out or account change. Trips, orders and positions are held by
 * ViewModels and survive rotation; the remembered repositories are rebuilt for the same account.
 * Each factory replaces its Firebase implementation in tests.
 */
@Composable
internal fun rememberSessionDependencies(
    userId: String,
    authRepository: AuthRepository,
    tripRepository: TripRepository?,
    tripRepositoryFactory: ((() -> String?) -> TripRepository)?,
    orderRepositoryFactory: ((() -> String?) -> OrderRepository)?,
    checklistRepositoryFactory: ((() -> String?) -> ShoppingChecklistRepository)?,
    savedSearchRepositoryFactory: ((() -> String?) -> SavedTripSearchRepository)?,
    notificationRepositoryFactory: ((() -> String?) -> NotificationRepository)?,
    positionRepositoryFactory: ((() -> String?) -> CommandoPositionRepository)?,
    publicProfileRepositoryFactory: ((() -> String?) -> PublicProfileRepository)? = null,
): SessionDependencies {
  val context = LocalContext.current
  val orders: SessionOrderViewModel = viewModel {
    val intentStore =
        context.applicationContext.getSharedPreferences(ORDER_INTENTS, Context.MODE_PRIVATE)
    SessionOrderViewModel(userId, authRepository, createSavedStateHandle(), intentStore) {
        currentUserId ->
      orderRepositoryFactory?.invoke(currentUserId) ?: OrderRepositoryFirestore(currentUserId)
    }
  }
  // Trips use the orders' session identity, so a late trip result cannot reach the next account.
  val trips: SessionTripRepositoryViewModel =
      viewModel(
          initializer =
              sessionTrips(
                  tripRepository,
                  tripRepositoryFactory,
                  authRepository,
                  orders::currentUserId,
              )
      )
  // Bound to the same session identity as the orders, so an account change ends it too.
  val checklists =
      remember(orders) {
        checklistRepositoryFactory?.invoke(orders::currentUserId)
            ?: ShoppingChecklistRepositoryFirestore(orders::currentUserId)
      }
  // Presets stay on this phone, one list per account (#191).
  val savedSearches =
      remember(orders) {
        savedSearchRepositoryFactory?.invoke(orders::currentUserId)
            ?: SavedTripSearchRepositoryLocal(context, orders::currentUserId)
      }
  // Kept on this phone, one value per account, like the presets (#546).
  val usualLocation =
      remember(orders) { UsualDeliveryLocationRepositoryLocal(context, orders::currentUserId) }
  // Lazily constructed so isolated previews and unrelated routes need no Firebase instance.
  val notifications =
      remember(orders) {
        lazy {
          notificationRepositoryFactory?.invoke(orders::currentUserId)
              ?: NotificationRepositoryFirestore(orders::currentUserId)
        }
      }
  val positions: SessionPositionRepository = viewModel {
    SessionPositionRepository {
      positionRepositoryFactory?.invoke(orders::currentUserId)
          ?: CommandoPositionRepositoryFirestore(orders::currentUserId)
    }
  }
  // Same identity as the orders; a new account gets a new, empty cache (#428).
  val cache: SessionCacheHolder = viewModel {
    SessionCacheHolder(SessionCache(orders::currentUserId), orders.sessionChanges)
  }
  return SessionDependencies(
      trips.repository,
      orders,
      checklists,
      savedSearches,
      notifications,
      positions.repository,
      remember(orders) {
        lazy {
          publicProfileRepositoryFactory?.invoke(orders::currentUserId)
              ?: PublicProfileRepositoryFirestore(orders::currentUserId)
        }
      },
      cache.cache,
      usualLocation,
  )
}

/** Retains one trip repository for the authenticated App entry, including activity recreation. */
private class SessionTripRepositoryViewModel(val repository: TripRepository) : ViewModel()

/** Retains a lazy position transport for the authenticated session, including rotation. */
private class SessionPositionRepository(create: () -> CommandoPositionRepository) : ViewModel() {
  val repository = lazy(create)
}

/**
 * Keeps the session cache across rotation. It is emptied as soon as [sessionChanges] reports that
 * the session ended, without waiting for the next access, and again when the App entry is cleared.
 *
 * [SessionOrderViewModel.sessionChanges] follows the latest auth state, so a sign-out followed by a
 * sign-in back faster than the collector runs can be seen as no change. In-app sign-out therefore
 * closes the cache directly through [signOutClosing].
 */
internal class SessionCacheHolder(val cache: SessionCache, sessionChanges: Flow<String?>) :
    ViewModel() {
  init {
    viewModelScope.launch {
      sessionChanges.first { it == null }
      cache.close()
    }
  }

  override fun onCleared() = cache.close()
}

/**
 * Runs [signOut] and, once it succeeds, closes [cache] at once. Unlike [SessionCacheHolder], this
 * does not depend on observing the conflated auth state, so a quick sign-in back cannot revive the
 * cache.
 */
internal fun signOutClosing(cache: SessionCache, signOut: () -> Boolean): Boolean =
    signOut().also { if (it) cache.close() }

/** Built outside the composition, so Compose adds no change checks for the captured values. */
private fun sessionTrips(
    tripRepository: TripRepository?,
    tripRepositoryFactory: ((() -> String?) -> TripRepository)?,
    authRepository: AuthRepository,
    currentUserId: () -> String?,
): CreationExtras.() -> SessionTripRepositoryViewModel = {
  SessionTripRepositoryViewModel(
      sessionTripRepository(tripRepository, tripRepositoryFactory, authRepository, currentUserId)
  )
}

/**
 * The session's trips: an injected repository, else the factory, else Firestore, all bound to
 * [currentUserId].
 */
internal fun sessionTripRepository(
    tripRepository: TripRepository?,
    tripRepositoryFactory: ((() -> String?) -> TripRepository)?,
    authRepository: AuthRepository,
    currentUserId: () -> String?,
): TripRepository =
    tripRepository
        ?: tripRepositoryFactory?.invoke(currentUserId)
        ?: TripRepositoryFirestore(authRepository, currentUserId = currentUserId)
