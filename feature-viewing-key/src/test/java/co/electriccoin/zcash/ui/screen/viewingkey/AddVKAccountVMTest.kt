package co.electriccoin.zcash.ui.screen.viewingkey

import android.app.Activity
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavOptionsBuilder
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.CustomNavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationRouterImpl
import co.electriccoin.zcash.ui.NavigatorImpl
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.design.KeyboardManager
import co.electriccoin.zcash.ui.screen.choosehwwallet.ChooseHWWalletArgs
import co.electriccoin.zcash.ui.screen.viewingkey.addaccount.AddVKAccountTag
import co.electriccoin.zcash.ui.screen.viewingkey.addaccount.AddVKAccountVM
import co.electriccoin.zcash.ui.screen.viewingkey.importvk.ImportVKArgs
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The "Add Account" sheet offers a hardware wallet only while a vendor is unconnected, always offers
 * the viewing key import, and hides itself before its choice replaces it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AddVKAccountVMTest {
    private val navigationRouter = mockk<NavigationRouter>(relaxed = true)

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun bothOptionsShowWhileAVendorIsUnconnected() =
        runTest {
            val vm = vm(listOf(mockk<ZodlAccount>(), mockk<KeystoneAccount>(), mockk<ViewOnlyAccount>()))
            collect(vm)

            assertEquals(
                listOf(AddVKAccountTag.CONNECT_HARDWARE_WALLET, AddVKAccountTag.IMPORT_VIEWING_KEY),
                assertNotNull(vm.state.value).options.map { it.testTag }
            )
        }

    @Test
    fun onlyTheImportShowsOnceEveryVendorIsConnected() =
        runTest {
            val vm = vm(listOf(mockk<ZodlAccount>(), mockk<KeystoneAccount>(), mockk<LedgerAccount>()))
            collect(vm)

            assertEquals(
                listOf(AddVKAccountTag.IMPORT_VIEWING_KEY),
                assertNotNull(vm.state.value).options.map { it.testTag }
            )
        }

    @Test
    fun twoAccountsOfOneVendorStillLeaveTheOtherVendorToConnect() =
        runTest {
            val vm = vm(listOf(mockk<ZodlAccount>(), mockk<KeystoneAccount>(), mockk<KeystoneAccount>()))
            collect(vm)

            assertEquals(
                listOf(AddVKAccountTag.CONNECT_HARDWARE_WALLET, AddVKAccountTag.IMPORT_VIEWING_KEY),
                assertNotNull(vm.state.value).options.map { it.testTag }
            )
        }

    @Test
    fun restoredSheetCanBeDismissedWhileAccountsLoad() =
        runTest {
            val accounts = MutableStateFlow<List<WalletAccount>?>(null)
            val vm = vm(accounts, navigationRouter)
            val loading = assertNotNull(vm.state.value)
            assertTrue(loading.isLoading)
            assertTrue(loading.options.isEmpty())
            loading.dismissButton.onClick()
            verify(exactly = 1) { navigationRouter.back() }

            collect(vm)
            accounts.value = listOf(mockk<ZodlAccount>())
            runCurrent()
            assertEquals(2, assertNotNull(vm.state.value).options.size)
        }

    @Test
    fun theImportHidesTheSheetThenReplacesIt() =
        runTest {
            val vm = vm(listOf(mockk<ZodlAccount>()))
            collect(vm)

            assertNotNull(vm.state.value).options.last().onClick()
            runCurrent()
            assertNull(vm.state.value)
            verify(exactly = 0) { navigationRouter.replace(any()) }

            advanceTimeBy(HIDE_DELAY_MS)
            runCurrent()
            verify(exactly = 1) { navigationRouter.replace(ImportVKArgs) }
        }

    @Test
    fun theHardwareWalletOptionHidesTheSheetThenReplacesItWithTheVendorPicker() =
        runTest {
            val vm = vm(listOf(mockk<ZodlAccount>()))
            collect(vm)

            val option = assertNotNull(vm.state.value).options.first()
            option.onClick()
            option.onClick()
            advanceTimeBy(HIDE_DELAY_MS)
            runCurrent()

            verify(exactly = 1) { navigationRouter.replace(ChooseHWWalletArgs) }
        }

    @Test
    fun dismissGoesBack() =
        runTest {
            val vm = vm(listOf(mockk<ZodlAccount>()))
            collect(vm)

            assertNotNull(vm.state.value).dismissButton.onClick()

            verify(exactly = 1) { navigationRouter.back() }
        }

    @Test
    fun ownedImportReplacesTheSheetAndRejectsAnInterveningRoute() = runTest {
        for (interrupted in listOf(false, true)) {
            val router = NavigationRouterImpl()
            val observation = router.registerEntryObserver()
            val sheet = ActiveNavigationEntry("add-wallet", null)
            observation.update(sheet)
            val sheetEntry = mockk<NavBackStackEntry>(relaxed = true) { every { id } returns sheet.id }
            val importEntry = mockk<NavBackStackEntry>(relaxed = true) { every { id } returns "import-key" }
            val scannerEntry = mockk<NavBackStackEntry>(relaxed = true) { every { id } returns "scanner" }
            var currentEntry = sheetEntry
            val controller = mockk<NavHostController> {
                every { currentBackStackEntry } answers { currentEntry }
                every { navigate(ImportVKArgs, any<NavOptionsBuilder.() -> Unit>()) } answers {
                    currentEntry = importEntry
                }
            }
            val navigator = NavigatorImpl(
                mockk<Activity>(), controller, KeyboardManager(isOpen = false, rootSoftwareKeyboardController = null)
            )
            val accepted = CompletableDeferred<Unit>()
            val releaseDelivery = CompletableDeferred<Unit>()
            val pipeline = backgroundScope.launch {
                router.observePipeline().collect { command ->
                    accepted.complete(Unit)
                    releaseDelivery.await()
                    navigator.executeCommand(command as CustomNavigationCommand)
                }
            }
            val vm = vm(MutableStateFlow(listOf(mockk<ZodlAccount>())), router, sheet.id)
            collect(vm)
            assertNotNull(vm.state.value).options.last().onClick()
            advanceTimeBy(HIDE_DELAY_MS)
            runCurrent()
            assertTrue(accepted.isCompleted)
            assertNull(vm.state.value)
            if (interrupted) {
                currentEntry = scannerEntry
                observation.update(ActiveNavigationEntry("scanner", null))
            }
            releaseDelivery.complete(Unit)
            runCurrent()
            assertEquals(if (interrupted) scannerEntry else importEntry, currentEntry)
            if (interrupted) assertNotNull(vm.state.value)
            pipeline.cancel()
            observation.close()
        }
    }

    @Test
    fun losingHardwareEligibilityKeepsViewingKeyImportAvailable() = runTest {
        val accounts = MutableStateFlow<List<WalletAccount>?>(listOf(mockk<ZodlAccount>()))
        val vm = vm(accounts, navigationRouter)
        collect(vm)
        assertNotNull(vm.state.value).options.first().onClick()
        accounts.value = accounts.value.orEmpty() + listOf(mockk<LedgerAccount>(), mockk<KeystoneAccount>())
        advanceTimeBy(HIDE_DELAY_MS)
        runCurrent()

        verify(exactly = 0) { navigationRouter.replace(any()) }
        assertEquals(1, assertNotNull(vm.state.value).options.size)
    }

    private fun vm(accounts: List<WalletAccount>?) =
        vm(MutableStateFlow(accounts), navigationRouter)

    private fun vm(accounts: MutableStateFlow<List<WalletAccount>?>, router: NavigationRouter, entry: String? = null) =
        AddVKAccountVM(
            getWalletAccounts =
                mockk<GetWalletAccountsUseCase> { every { observe() } returns accounts },
            navigationRouter = router,
            sourceEntryId = entry,
        )

    private fun TestScope.collect(vm: AddVKAccountVM) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { } }
        runCurrent()
    }

    private companion object {
        const val HIDE_DELAY_MS = 351L
    }
}
