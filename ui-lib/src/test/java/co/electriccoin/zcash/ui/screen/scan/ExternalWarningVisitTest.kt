package co.electriccoin.zcash.ui.screen.scan

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import co.electriccoin.zcash.ui.CustomNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigatorImpl
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.repository.WalletRepository
import co.electriccoin.zcash.ui.common.usecase.RescanQrUseCase
import co.electriccoin.zcash.ui.common.viewmodel.SecretState
import co.electriccoin.zcash.ui.design.KeyboardManager
import co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScanViewModel
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.Runs
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class ExternalWarningVisitTest {
    private val pending = slot<(NavBackStackEntry?) -> NavigationCommand?>()
    private val router = mockk<NavigationRouter> {
        every { custom(capture(pending)) } just Runs
    }
    private val access = AppAccessSession().apply { unlock() }
    private val walletState = MutableStateFlow(SecretState.READY)
    private val wallet = mockk<WalletRepository> { every { secretState } returns walletState }
    private val vm = ThirdPartyScanViewModel(RescanQrUseCase(wallet, router), router, access)
    private val entry = mockk<NavBackStackEntry> { every { id } returns "warning" }

    @Test
    fun returningToTheWarningDoesNotReviveEarlierActions() {
        val original = ScreenVisit()
        val displayed = vm.stateForVisit(entry.id, true, original, access.grant.value)
        original.end()
        val next = vm.stateForVisit(entry.id, true, ScreenVisit(), access.grant.value)
        displayed.onBack()
        displayed.onScanClick()
        verify(exactly = 0) { router.custom(any()) }

        next.onScanClick()
        val command = assertIs<NavigationCommand.FromEntry>(pending.captured.invoke(entry))
        assertEquals(NavigationCommand.Replace(listOf(ScanArgs(ScanFlow.HOMEPAGE))), command.resolve(entry))
        walletState.value = SecretState.LOADING
        assertEquals(NavigationCommand.Back, command.resolve(entry))
    }

    @Test
    fun onboardingRescanReturnsEvenIfWalletReadinessIsPublished() {
        vm.stateForVisit(entry.id, false, ScreenVisit(), access.grant.value).onScanClick()
        val command = assertIs<NavigationCommand.FromEntry>(pending.captured.invoke(entry))
        assertEquals(NavigationCommand.Back, command.resolve(entry))
        assertNull(command.resolve(null))
    }

    @Test
    fun relockWhileClosingTheKeyboardRefusesThePendingBack() = runTest {
        vm.stateForVisit(entry.id, true, ScreenVisit(), access.grant.value).onBack()
        val controller = mockk<NavHostController> { every { currentBackStackEntry } returns entry }
        val keyboard = mockk<KeyboardManager> {
            coEvery { close() } answers { access.lock() }
        }
        val navigator = NavigatorImpl(mockk(), controller, keyboard, mockk(), mockk(), mockk())
        navigator.executeCommand(CustomNavigationCommand(pending.captured))
        verify(exactly = 0) { controller.popBackStack() }
    }
}
