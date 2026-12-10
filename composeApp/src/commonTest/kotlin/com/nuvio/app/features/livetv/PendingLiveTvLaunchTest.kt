package com.nuvio.app.features.livetv

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.nuvio.app.features.livetv.player.PendingLiveTvLaunch
import com.nuvio.app.navigation.NuvioNavigator
import com.nuvio.app.navigation.PlayerRoute
import com.nuvio.app.navigation.TabsRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class PendingLiveTvLaunchTest {
    @Test
    fun anotherPlayerRetainsNavigationWhenTheProviderAnswersLate() = runTest {
        val pending = PendingLiveTvLaunch(this)
        val nav = navigator(pending)
        val lateProvider = CompletableDeferred<Long>()
        pending.start(prepare = { withContext(NonCancellable) { lateProvider.await() } }) { result ->
            nav.navigate(PlayerRoute(launchId = result.getOrThrow()!!, title = "Live channel"))
        }
        runCurrent()

        val onDemand = PlayerRoute(launchId = 2L, title = "Movie")
        nav.navigate(onDemand)
        lateProvider.complete(1L)
        runCurrent()

        assertEquals(listOf(TabsRoute, onDemand), nav.routes)
    }

    @Test
    fun replacingAChannelRequestStillLetsTheNewChannelOpen() = runTest {
        val pending = PendingLiveTvLaunch(this)
        val nav = navigator(pending)
        val first = CompletableDeferred<Long>()
        pending.start(prepare = { first.await() }) { result ->
            nav.navigate(PlayerRoute(launchId = result.getOrThrow()!!, title = "First channel"))
        }
        runCurrent()

        val second = PlayerRoute(launchId = 2L, title = "Second channel")
        pending.start(prepare = { second.launchId }) { result ->
            assertEquals(second.launchId, result.getOrThrow())
            nav.navigate(second)
        }
        first.complete(1L)
        runCurrent()

        assertEquals(listOf(TabsRoute, second), nav.routes)
    }

    private fun navigator(pending: PendingLiveTvLaunch) = NuvioNavigator(
        backStack = NavBackStack<NavKey>(TabsRoute),
        beforeNavigate = { if (it is PlayerRoute) pending.cancel() },
    )
}
