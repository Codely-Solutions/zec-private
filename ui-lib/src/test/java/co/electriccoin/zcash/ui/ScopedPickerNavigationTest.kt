package co.electriccoin.zcash.ui

import android.app.Activity
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.DialogNavigator
import androidx.navigation.compose.composable
import androidx.navigation.compose.dialog
import androidx.navigation.createGraph
import androidx.navigation.toRoute
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.usecase.GetABContactsUseCase
import co.electriccoin.zcash.ui.common.usecase.GetABSwapContactsUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToScanGenericAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSwapAssetPickerUseCase
import co.electriccoin.zcash.ui.design.KeyboardManager
import co.electriccoin.zcash.ui.screen.addressbook.AddressBookVM
import co.electriccoin.zcash.ui.screen.contact.AddGenericABContactArgs
import co.electriccoin.zcash.ui.screen.home.HomeArgs
import co.electriccoin.zcash.ui.screen.redeemgift.ScanGiftCardArgs
import co.electriccoin.zcash.ui.screen.scan.ScanGenericAddressArgs
import co.electriccoin.zcash.ui.screen.swap.ab.AddSwapABContactArgs
import co.electriccoin.zcash.ui.screen.swap.ab.SelectABSwapRecipientArgs
import co.electriccoin.zcash.ui.screen.swap.ab.SelectSwapABRecipientVM
import co.electriccoin.zcash.ui.screen.swap.picker.SwapAssetPickerArgs
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class ScopedPickerNavigationTest {
    @Test
    fun coveredPickerLeavesTheScannerOpenAndReturnsOnlyToItsCaller() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = pickerGraph()
            val picker = NavigateToSwapAssetPickerUseCase(collectNavigation(controller))
            val caller = checkNotNull(controller.currentBackStackEntry).id
            val result = async { picker(onlyChainTicker = "eth", sourceEntryId = caller) }
            try {
                runCurrent()
                val pickerEntry = checkNotNull(controller.currentBackStackEntry)
                val args = pickerEntry.toRoute<SwapAssetPickerArgs>()
                picker.requests.retireOrphan(args.requestId, pickerEntry.id)
                assertEquals(pickerEntry.id, controller.currentBackStackEntry?.id)
                controller.navigate(ScanGiftCardArgs(isFromExternalLink = true))
                val scanner = checkNotNull(controller.currentBackStackEntry).id
                val asset = SwapAssetTestFixture.asset(tokenTicker = "eth", chainTicker = "eth")

                picker.onSelected(asset, args)
                assertEquals(scanner, controller.currentBackStackEntry?.id)
                assertFalse(result.isCompleted)
                assertNull(picker(sourceEntryId = caller))
                assertEquals(scanner, controller.currentBackStackEntry?.id)

                assertTrue(controller.popBackStack())
                picker.onSelected(asset, args)
                assertEquals(asset, result.await())
                assertEquals(caller, controller.currentBackStackEntry?.id)

                val restored = SwapAssetPickerArgs(onlyChainTicker = null)
                controller.navigate(restored)
                val orphan = checkNotNull(controller.currentBackStackEntry).id
                picker.onSelected(asset, restored)
                assertEquals(orphan, controller.currentBackStackEntry?.id)
                picker.requests.retireOrphan(restored.requestId, orphan)
                assertEquals(caller, controller.currentBackStackEntry?.id)
                controller.navigate(restored)
                picker.onSelectionCancelled(restored)
                assertEquals(caller, controller.currentBackStackEntry?.id)
            } finally {
                result.cancel()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun theLatestQueuedOpenKeepsItsLiveRequest() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = pickerGraph()
            val resumeNavigation = CompletableDeferred<Unit>()
            val picker = NavigateToSwapAssetPickerUseCase(collectNavigation(controller) { resumeNavigation.await() })
            val caller = checkNotNull(controller.currentBackStackEntry).id
            val first = async { picker(onlyChainTicker = "eth", sourceEntryId = caller) }
            val second = async { picker(onlyChainTicker = "sol", sourceEntryId = caller) }
            runCurrent()

            resumeNavigation.complete(Unit)
            runCurrent()

            val args = checkNotNull(controller.currentBackStackEntry).toRoute<SwapAssetPickerArgs>()
            assertEquals("sol", args.onlyChainTicker)
            assertNull(first.await())
            val asset = SwapAssetTestFixture.asset(tokenTicker = "sol", chainTicker = "sol")
            picker.onSelected(asset, args)
            assertEquals(asset, second.await())
            assertEquals(caller, controller.currentBackStackEntry?.id)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun scannerReplacingADialogPickerCancelsItsPendingChoice() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = pickerGraph(floating = true)
            val picker = NavigateToSwapAssetPickerUseCase(collectNavigation(controller))
            val caller = checkNotNull(controller.currentBackStackEntry).id
            val result = async { picker(sourceEntryId = caller) }
            runCurrent()
            val args = checkNotNull(controller.currentBackStackEntry).toRoute<SwapAssetPickerArgs>()
            controller.navigate(ScanGiftCardArgs(isFromExternalLink = true))
            val scanner = checkNotNull(controller.currentBackStackEntry).id
            runCurrent()

            assertTrue(result.isCompleted)
            assertNull(result.await())
            picker.onSelected(SwapAssetTestFixture.asset(tokenTicker = "eth"), args)
            assertEquals(scanner, controller.currentBackStackEntry?.id)
            assertTrue(controller.popBackStack())
            assertEquals(caller, controller.currentBackStackEntry?.id)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun anOrphanedPickerClosesAfterTheFirstBackCommandTimesOut() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = pickerGraph(floating = true)
            val caller = checkNotNull(controller.currentBackStackEntry).id
            val restored = SwapAssetPickerArgs(onlyChainTicker = null)
            controller.navigate(restored)
            val orphan = checkNotNull(controller.currentBackStackEntry).id
            val resumeNavigation = CompletableDeferred<Unit>()
            val picker = NavigateToSwapAssetPickerUseCase(collectNavigation(controller) { resumeNavigation.await() })
            backgroundScope.launch { picker.requests.retireOrphan(restored.requestId, orphan) }

            advanceTimeBy(2_000)
            runCurrent()
            assertEquals(orphan, controller.currentBackStackEntry?.id)

            resumeNavigation.complete(Unit)
            advanceTimeBy(500)
            runCurrent()
            assertEquals(caller, controller.currentBackStackEntry?.id)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun aQueuedManualEntryDoesNotFollowThePickerIntoANewVisit() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = pickerGraph()
            val args = SelectABSwapRecipientArgs(network = "btc")
            controller.navigate(args)
            val picker = checkNotNull(controller.currentBackStackEntry).id
            val resumeNavigation = CompletableDeferred<Unit>()
            val router = collectNavigation(controller) { resumeNavigation.await() }
            val viewModel = SelectSwapABRecipientVM(
                getAddressBookSwapContacts = mockk<GetABSwapContactsUseCase> {
                    every { observe() } returns flowOf(emptyList())
                },
                args = args,
                navigateToSelectSwapRecipient = mockk(),
                navigationRouter = router,
                navigateToScanAddress = mockk(),
                sourceEntryId = picker,
            )

            viewModel.state.value.manualButton.onClick()
            runCurrent()
            controller.navigate(ScanGiftCardArgs(isFromExternalLink = true))
            assertTrue(controller.popBackStack())
            resumeNavigation.complete(Unit)
            runCurrent()

            assertEquals(picker, controller.currentBackStackEntry?.id)
            viewModel.state.value.manualButton.onClick()
            runCurrent()
            assertEquals(
                AddSwapABContactArgs(address = null, network = "btc"),
                checkNotNull(controller.currentBackStackEntry).toRoute<AddSwapABContactArgs>()
            )
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun aQueuedQrTapCannotOpenTheScannerDuringAReturnedVisit() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = pickerGraph()
            val caller = checkNotNull(controller.currentBackStackEntry).id
            val resumeNavigation = CompletableDeferred<Unit>()
            val router = collectNavigation(controller) { resumeNavigation.await() }
            val scanner = NavigateToScanGenericAddressUseCase(router, AppAccessSession().apply { unlock() })
            val stale = async { scanner.scanFrom(caller) }
            runCurrent()

            controller.navigate(ScanGiftCardArgs(isFromExternalLink = true))
            assertTrue(controller.popBackStack())
            resumeNavigation.complete(Unit)
            runCurrent()

            assertNull(stale.await())
            assertEquals(caller, controller.currentBackStackEntry?.id)
            val retry = async { scanner.scanFrom(caller) }
            runCurrent()
            val current = checkNotNull(controller.currentBackStackEntry)
            val args = current.toRoute<ScanGenericAddressArgs>()
            assertTrue(scanner.owns(args))
            scanner.onScanCancelled(args, current.id)
            assertNull(retry.await())
            assertEquals(caller, controller.currentBackStackEntry?.id)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun aQueuedBackCannotDismissAScannerAfterItReturnsToForeground() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = pickerGraph()
            val caller = checkNotNull(controller.currentBackStackEntry).id
            val args = ScanGenericAddressArgs()
            controller.navigate(args)
            val entry = checkNotNull(controller.currentBackStackEntry).id
            val resumeNavigation = CompletableDeferred<Unit>()
            val router = collectNavigation(controller) { resumeNavigation.await() }
            val scanner = NavigateToScanGenericAddressUseCase(router, AppAccessSession().apply { unlock() })
            val stale = launch { scanner.onScanCancelled(args, entry) }
            runCurrent()

            controller.navigate(ScanGiftCardArgs(isFromExternalLink = true))
            assertTrue(controller.popBackStack())
            resumeNavigation.complete(Unit)
            stale.join()
            assertEquals(entry, controller.currentBackStackEntry?.id)

            scanner.onScanCancelled(args, entry)
            assertEquals(caller, controller.currentBackStackEntry?.id)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun scannerBackRequiresTheSameForegroundAndChecksWhetherItCanLeave() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = pickerGraph()
            val caller = checkNotNull(controller.currentBackStackEntry).id
            controller.navigate(ScanGenericAddressArgs())
            val entry = checkNotNull(controller.currentBackStackEntry).id
            val resumeNavigation = CompletableDeferred<Unit>()
            val router = collectNavigation(controller) { resumeNavigation.await() }
            var canLeave = true

            router.backFromForeground(this, entry) { canLeave }
            runCurrent()
            controller.navigate(ScanGiftCardArgs(isFromExternalLink = true))
            assertTrue(controller.popBackStack())
            resumeNavigation.complete(Unit)
            runCurrent()
            assertEquals(entry, controller.currentBackStackEntry?.id)

            router.backFromForeground(this, entry) { canLeave }
            canLeave = false
            runCurrent()
            assertEquals(entry, controller.currentBackStackEntry?.id)

            canLeave = true
            router.backFromForeground(this, entry) { canLeave }
            runCurrent()
            assertEquals(caller, controller.currentBackStackEntry?.id)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun genericScannerKeepsItsRequestThroughHostRecreation() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = pickerGraph()
            val caller = checkNotNull(controller.currentBackStackEntry).id
            val router = NavigationRouterImpl()
            val scanner = NavigateToScanGenericAddressUseCase(router, AppAccessSession().apply { unlock() })
            lateinit var host: ActiveNavigationEntryObserver
            collectNavigation(controller, router, onObserver = { host = it })
            val result = async { scanner.scanFrom(caller) }
            runCurrent()
            val current = checkNotNull(controller.currentBackStackEntry)
            val args = current.toRoute<ScanGenericAddressArgs>()

            host.closeForConfigurationChange()
            runCurrent()
            assertNull(router.activeEntry.value)
            assertTrue(scanner.owns(args))

            router.registerEntryObserver().update(current.toActiveNavigationEntry())
            assertTrue(scanner.onScanned("test-address", null, args, sourceEntryId = current.id))
            assertEquals("test-address", result.await()?.address)
            assertEquals(caller, controller.currentBackStackEntry?.id)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun genericScannerCannotKeepTheRequestAfterRelock() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = pickerGraph()
            val caller = checkNotNull(controller.currentBackStackEntry).id
            val router = collectNavigation(controller)
            val access = AppAccessSession().apply { unlock() }
            val scanner = NavigateToScanGenericAddressUseCase(router, access)
            val result = async { scanner.scanFrom(caller) }
            runCurrent()
            val current = checkNotNull(controller.currentBackStackEntry)
            val args = current.toRoute<ScanGenericAddressArgs>()

            access.lock()
            access.unlock()
            assertNull(result.await())
            assertFalse(scanner.owns(args))
            assertFalse(scanner.onScanned("test-address", null, args, sourceEntryId = current.id))
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun ordinaryAddressBookOnlyOpensManualEntryForTheCurrentVisit() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = pickerGraph()
            val caller = checkNotNull(controller.currentBackStackEntry).id
            val resumeNavigation = CompletableDeferred<Unit>()
            val router = collectNavigation(controller) { resumeNavigation.await() }
            val viewModel = AddressBookVM(
                getAddressBookContacts = mockk<GetABContactsUseCase> {
                    every { observe(zcashContactsOnly = false) } returns flowOf(emptyList())
                },
                navigationRouter = router,
                navigateToScanGenericAddressUseCase = mockk(),
                sourceEntryId = caller,
            )
            viewModel.state.value.manualButton.onClick()
            runCurrent()
            controller.navigate(ScanGiftCardArgs(isFromExternalLink = true))
            assertTrue(controller.popBackStack())
            resumeNavigation.complete(Unit)
            runCurrent()

            assertEquals(caller, controller.currentBackStackEntry?.id)
            viewModel.state.value.manualButton.onClick()
            runCurrent()
            assertEquals(
                AddGenericABContactArgs(address = null),
                checkNotNull(controller.currentBackStackEntry).toRoute<AddGenericABContactArgs>(),
            )
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun pickerGraph(floating: Boolean = false) = NavHostController(RuntimeEnvironment.getApplication()).apply {
        navigatorProvider.addNavigator(ComposeNavigator())
        navigatorProvider.addNavigator(DialogNavigator())
        graph = createGraph(startDestination = HomeArgs) {
            composable<HomeArgs> {}
            if (floating) dialog<SwapAssetPickerArgs> {} else composable<SwapAssetPickerArgs> {}
            composable<ScanGiftCardArgs> {}
            composable<ScanGenericAddressArgs> {}
            composable<SelectABSwapRecipientArgs> {}
            composable<AddSwapABContactArgs> {}
            composable<AddGenericABContactArgs> {}
        }
    }

    private fun TestScope.collectNavigation(
        controller: NavHostController,
        router: NavigationRouterImpl = NavigationRouterImpl(),
        onObserver: (ActiveNavigationEntryObserver) -> Unit = {},
        awaitStart: suspend () -> Unit = {},
    ): NavigationRouter {
        val observer = router.registerEntryObserver()
        onObserver(observer)
        val listener = NavController.OnDestinationChangedListener { nav, _, _ ->
            observer.update(nav.currentBackStackEntry?.toActiveNavigationEntry())
        }
        controller.addOnDestinationChangedListener(listener)
        val navigator = NavigatorImpl(mockk<Activity>(), controller, KeyboardManager(false, null))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            try {
                awaitStart()
                router.observePipeline().collect { command ->
                    when (command) {
                        is CustomNavigationCommand -> navigator.executeCommand(command)
                        is NavigationCommand -> navigator.executeCommand(command)
                    }
                }
            } finally {
                controller.removeOnDestinationChangedListener(listener)
                observer.close()
            }
        }
        return router
    }
}
