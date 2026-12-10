// AI assistance: Claude Code (#546).
package com.commando.app.data.repository

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.profile.UsualDeliveryLocationRepositoryLocal
import com.commando.app.data.repository.ratings.context
import com.commando.app.data.repository.trips.TripError
import com.commando.app.model.Location
import com.commando.app.model.TripLocations
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class UsualDeliveryLocationRepositoryLocalTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val prefs = context.getSharedPreferences("usual_delivery_location", Context.MODE_PRIVATE)
  private val rolex = TripLocations.handoffPoints[0]
  private val ce = TripLocations.handoffPoints[4]
  private var uid: String? = "alice"
  private val denied = RepositoryResult.Error(TripError.PermissionDenied)

  @Before
  @After
  fun clear() {
    prefs.edit().clear().commit()
  }

  private fun TestScope.repo(user: () -> String? = { uid }, ctx: Context = context) =
      UsualDeliveryLocationRepositoryLocal(ctx, user, UnconfinedTestDispatcher(testScheduler))

  @Test
  fun savedPointIsReadBackByAFreshInstance() = runTest {
    assertEquals(RepositoryResult.Success(null), repo().get())
    assertEquals(RepositoryResult.Success(Unit), repo().set(ce))
    assertEquals(RepositoryResult.Success(ce), repo().get())
  }

  @Test
  fun settingNullClearsTheSavedPoint() = runTest {
    repo().set(ce)
    assertEquals(RepositoryResult.Success(Unit), repo().set(null))
    assertEquals(RepositoryResult.Success(null), repo().get())
  }

  @Test
  fun eachAccountOnlySeesItsOwnPoint() = runTest {
    repo().set(ce)
    uid = "bob"
    assertEquals(RepositoryResult.Success(null), repo().get())
    repo().set(rolex)
    assertEquals(RepositoryResult.Success(rolex), repo().get())
    uid = "alice"
    assertEquals(RepositoryResult.Success(ce), repo().get())
  }

  @Test
  fun signedOutIsDeniedAndNeitherReadsNorWrites() = runTest {
    repo().set(ce)
    val stored = prefs.all.toMap()
    uid = null
    assertEquals(denied, repo().get())
    assertEquals(denied, repo().set(rolex))
    assertEquals(denied, repo().set(null))
    assertEquals(stored, prefs.all.toMap())
  }

  @Test
  fun accountChangeDuringACallIsDenied() = runTest {
    repo().set(ce)
    var calls = 0
    val switching = { if (calls++ % 2 == 0) "alice" else "bob" }
    assertEquals(denied, repo(switching).get())
    assertEquals(denied, repo(switching).set(rolex))
    assertNull(prefs.getString("bob", null))
  }

  @Test
  fun pointOutsideTheFixedListIsInvalidAndNotWritten() = runTest {
    val outside = Location("Somewhere else", 46.0, 6.0)
    assertEquals(RepositoryResult.Error(TripError.InvalidData), repo().set(outside))
    assertEquals(RepositoryResult.Error(TripError.InvalidData), repo().set(ce.copy(latitude = 0.0)))
    assertTrue(prefs.all.isEmpty())
  }

  @Test
  fun unknownStoredNameIsIgnored() = runTest {
    prefs.edit().putString("alice", "Old building").commit()
    assertEquals(RepositoryResult.Success(null), repo().get())
  }

  @Test
  fun failedCommitIsUnknown() = runTest {
    val failing = mockk<SharedPreferences>(relaxed = true)
    every { failing.edit().putString(any(), any()).commit() } returns false
    val ctx = mockk<Context>()
    every { ctx.applicationContext.getSharedPreferences(any(), any()) } returns failing
    assertEquals(RepositoryResult.Error(TripError.Unknown), repo(ctx = ctx).set(ce))
  }
}
