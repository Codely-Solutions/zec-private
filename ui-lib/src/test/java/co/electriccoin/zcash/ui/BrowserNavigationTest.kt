package co.electriccoin.zcash.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.toRoute
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProviderImpl
import co.electriccoin.zcash.ui.design.KeyboardManager
import co.electriccoin.zcash.ui.screen.ExternalUrl
import co.electriccoin.zcash.ui.screen.about.AboutArgs
import co.electriccoin.zcash.ui.screen.home.HomeArgs
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserNavigationTest {
    class BrowserHost : Activity() {
        var failure: RuntimeException? = null
        var opened: String? = null

        override fun startActivity(intent: Intent, options: Bundle?) {
            failure?.let { throw it }
            opened = intent.dataString
        }
    }

    @Test
    fun rejectedLinksKeepTheCurrentScreenAndAllowRetry() = runTest {
        val controller = Robolectric.buildActivity(BrowserHost::class.java).setup()
        try {
            val activity = controller.get()
            val nav = NavHostController(activity).apply {
                navigatorProvider.addNavigator(ComposeNavigator())
                graph = createGraph(startDestination = HomeArgs) {
                    composable<HomeArgs> {}
                    composable<AboutArgs> {}
                }
                navigate(AboutArgs)
            }
            val about = checkNotNull(nav.currentBackStackEntry)
            var permitted = true
            var whileReading: () -> Unit = {}
            val source = NavigationOrigins().apply {
                bindOrigin { NavigationOrigin(checkNotNull(nav.currentBackStackEntry).id) { permitted } }
            }
            val navigator = NavigatorImpl(
                activity, nav, KeyboardManager(false, null),
                mockk { coEvery { get() } returns null },
                mockk { coEvery { get() } answers { whileReading(); null } },
                source,
            )
            val link = ExternalUrl("https://example.invalid/update")
            val routes = listOf(link)
            whileReading = { permitted = false }
            navigator.executeCommand(NavigationCommand.Replace(routes))
            assertSame(about, nav.currentBackStackEntry)
            assertEquals(null, activity.opened)
            permitted = true
            whileReading = { nav.navigate(AboutArgs) }
            navigator.executeCommand(NavigationCommand.Replace(routes))
            assertEquals(null, activity.opened)
            nav.popBackStack()
            whileReading = {}
            activity.failure = ActivityNotFoundException()
            navigator.executeCommand(NavigationCommand.Forward(routes))
            activity.failure = SecurityException()
            navigator.executeCommand(NavigationCommand.Replace(routes))
            navigator.executeCommand(NavigationCommand.ReplaceFrom(AboutArgs::class, routes))
            navigator.executeCommand(NavigationCommand.ReplaceAll(routes))
            assertSame(about, nav.currentBackStackEntry)
            assertEquals(4, ShadowToast.shownToastCount())
            assertEquals(activity.getString(R.string.private_link_failed), ShadowToast.getTextOfLatestToast())
            activity.failure = null
            navigator.executeCommand(NavigationCommand.Replace(routes))
            assertEquals(link.url, activity.opened)
            assertEquals(HomeArgs, nav.currentBackStackEntry?.toRoute<HomeArgs>())
            activity.opened = null
            val mixed = NavigationCommand.Forward(listOf(AboutArgs, link))
            whileReading = { permitted = false }
            navigator.executeCommand(mixed)
            assertEquals(null, activity.opened)
            assertEquals(HomeArgs, nav.currentBackStackEntry?.toRoute<HomeArgs>())
            permitted = true
            whileReading = {}
            navigator.executeCommand(mixed)
            assertEquals(link.url, activity.opened)
            assertEquals(AboutArgs, nav.currentBackStackEntry?.toRoute<AboutArgs>())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun onlyRealStartsRestoreForegroundAfterLeavingTheWallet() = runTest {
        val provider = ApplicationStateProviderImpl()
        val arrivals = mutableListOf<Unit>()
        assertFalse(provider.isInForeground.value)
        backgroundScope.launch { provider.observeOnForeground().take(2).toList(arrivals) }
        yield()
        repeat(2) {
            provider.onApplicationLifecycleChanged(Lifecycle.Event.ON_START)
            provider.onApplicationLifecycleChanged(Lifecycle.Event.ON_RESUME)
            yield()
            assertTrue(provider.isInForeground.value)
            provider.onApplicationLifecycleChanged(Lifecycle.Event.ON_STOP)
            yield()
            assertFalse(provider.isInForeground.value)
        }
        assertEquals(2, arrivals.size)
    }
}
