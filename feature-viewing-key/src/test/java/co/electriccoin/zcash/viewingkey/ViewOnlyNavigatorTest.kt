package co.electriccoin.zcash.viewingkey

import android.app.Activity
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import co.electriccoin.zcash.ui.CustomNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouterImpl
import co.electriccoin.zcash.ui.NavigatorImpl
import co.electriccoin.zcash.ui.design.KeyboardManager
import co.electriccoin.zcash.ui.screen.viewingkey.addaccount.AddVKAccountArgs
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ViewOnlyNavigatorTest {
    @Test
    fun addAccountCommitsOnlyForTheStillAuthorizedOrigin() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (change in PendingChange.entries) {
                val origin = entry("wallet-list")
                val scanner = entry("scanner")
                val addAccount = entry("add-account")
                var currentEntry = origin
                var appAccess = true
                var sameVisit = true
                val controller = mockk<NavHostController> {
                    every { currentBackStackEntry } answers { currentEntry }
                    every { navigate(AddVKAccountArgs) } answers { currentEntry = addAccount }
                }
                val router = NavigationRouterImpl()
                val navigator = NavigatorImpl(
                    activity = mockk<Activity>(),
                    navController = controller,
                    keyboardManager = KeyboardManager(isOpen = false, rootSoftwareKeyboardController = null),
                    canCommitOwnedNavigation = { appAccess },
                )
                val accepted = CompletableDeferred<Unit>()
                val resume = CompletableDeferred<Unit>()
                val pipeline = backgroundScope.launch {
                    router.observePipeline().collect { command ->
                        accepted.complete(Unit)
                        resume.await()
                        when (command) {
                            is CustomNavigationCommand -> navigator.executeCommand(command)
                            is NavigationCommand -> navigator.executeCommand(command)
                        }
                    }
                }
                val request = async { ViewOnlyNavigatorImpl(router).forwardToAddAccount(origin.id) { sameVisit } }
                runCurrent()
                assertTrue(accepted.isCompleted)

                when (change) {
                    PendingChange.NONE -> Unit
                    PendingChange.REPLACED -> currentEntry = scanner
                    PendingChange.RELOCKED -> appAccess = false
                    PendingChange.REENTERED -> sameVisit = false
                }
                resume.complete(Unit)
                request.await()
                val shouldOpen = change == PendingChange.NONE
                verify(exactly = if (shouldOpen) 1 else 0) { controller.navigate(AddVKAccountArgs) }
                if (!shouldOpen) assertEquals(if (change == PendingChange.REPLACED) scanner else origin, currentEntry)
                pipeline.cancel()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun entry(entryId: String) = mockk<NavBackStackEntry> { every { id } returns entryId }

    private enum class PendingChange { NONE, REPLACED, RELOCKED, REENTERED }
}
