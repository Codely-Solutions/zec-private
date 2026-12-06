package co.electriccoin.zcash.ui.screen.scan

import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.repository.WalletRepository
import co.electriccoin.zcash.ui.common.usecase.RescanQrUseCase
import co.electriccoin.zcash.ui.common.viewmodel.SecretState
import co.electriccoin.zcash.ui.screen.redeemgift.RecordingNavigationRouter
import co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScanViewModel
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ThirdPartyScanOwnershipTest {
    private val dispatcher = StandardTestDispatcher()
    private val router = RecordingNavigationRouter()
    private val access = AppAccessSession().apply { unlock() }
    private val wallet = mockk<WalletRepository> {
        every { secretState } returns MutableStateFlow(SecretState.READY)
    }

    @BeforeTest
    fun prepare() {
        Dispatchers.setMain(dispatcher)
        router.activeEntry.value = ActiveNavigationEntry(ENTRY, null, hostResumed = true)
    }

    @AfterTest
    fun reset() = Dispatchers.resetMain()

    @Test
    fun savedActionsExpireAfterRelockAndReactivation() = runTest(dispatcher) {
        val vm = render(walletRoutesAllowed = true)
        val original = vm.state.value
        router.deferOwnedDelivery = true
        original.onScanClick()
        runCurrent()
        access.lock()
        access.unlock()
        router.activeEntry.value = router.activeEntry.value?.copy(foregroundActivation = 2)
        runCurrent()

        router.deliverOwnedCommands()
        original.onBack()
        runCurrent()
        assertTrue(router.replacedRoutes.isEmpty())
        assertEquals(0, router.backCount)

        router.deferOwnedDelivery = false
        vm.state.value.onScanClick()
        runCurrent()
        assertEquals(listOf<Any>(ScanArgs(ScanFlow.HOMEPAGE)), router.replacedRoutes)
    }

    @Test
    fun theFreshOnboardingActionReturnsToThePreviousScreen() = runTest(dispatcher) {
        val vm = render(walletRoutesAllowed = false)
        vm.state.value.onScanClick()
        runCurrent()
        assertEquals(1, router.backCount)
        assertTrue(router.replacedRoutes.isEmpty())
    }

    private fun TestScope.render(walletRoutesAllowed: Boolean): ThirdPartyScanViewModel {
        val vm = ThirdPartyScanViewModel(RescanQrUseCase(wallet, router), router, access, ENTRY, walletRoutesAllowed)
        backgroundScope.launch { vm.state.collect {} }
        runCurrent()
        return vm
    }

    private companion object {
        const val ENTRY = "external-qr"
    }
}
