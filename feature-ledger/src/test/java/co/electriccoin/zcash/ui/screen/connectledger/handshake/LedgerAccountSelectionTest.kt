package co.electriccoin.zcash.ui.screen.connectledger.handshake

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.WalletActionOrigin
import co.electriccoin.zcash.ui.common.usecase.PairLedgerDeviceResult
import co.electriccoin.zcash.ui.common.usecase.PairLedgerDeviceUseCase
import co.electriccoin.zcash.ui.common.usecase.SelectWalletAccountUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LedgerAccountSelectionTest : LedgerHandshakeFixture() {
    @Test
    fun retryAfterStorageFailureSelectsOnceAndReturnsOnlyFromTheSameScreen() = runTest(dispatcher) {
        val select = mockk<SelectWalletAccountUseCase>()
        var attempts = 0
        every { select.selectionRevision } returns 12L
        coEvery { select.selectIfAllowed(any(), 4L, any()) } answers {
            assertTrue(thirdArg<() -> Boolean>()())
            if (++attempts == 1) throw java.io.IOException()
            12L
        }
        val router = mockk<NavigationRouter>()
        val command = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        every { router.custom(capture(command)) } returns Unit
        val vm = existingLedger(select, router)
        val go = assertNotNull(vm.state.value.errorSheet?.primary)
        go.onClick()
        go.onClick()
        runCurrent()
        assertEquals(1, attempts)
        assertFalse(command.isCaptured)
        val retry = assertNotNull(vm.state.value.selectionError?.confirmButtonState)
        retry.onClick()
        runCurrent()
        assertNull(vm.state.value.selectionError)
        assertEquals(2, attempts)
        val entry = mockk<NavBackStackEntry> { every { id } returns "ledger" }
        val pending = assertIs<NavigationCommand.FromEntry>(command.captured(entry))
        assertEquals(NavigationCommand.BackToRoot, pending.resolve(entry))
        runCurrent()
        retry.onClick()
        runCurrent()
        assertEquals(2, attempts)
    }

    @Test
    fun backRevokesAWaitingSelectionAndIgnoresTheOldButton() = runTest(dispatcher) {
        val select = mockk<SelectWalletAccountUseCase>()
        val permits = slot<() -> Boolean>()
        coEvery { select.selectIfAllowed(any(), 4L, capture(permits)) } coAnswers { awaitCancellation() }
        val router = mockk<NavigationRouter>(relaxed = true)
        val vm = existingLedger(select, router)
        val go = assertNotNull(vm.state.value.errorSheet?.primary)
        go.onClick()
        runCurrent()
        assertTrue(permits.captured())
        vm.state.value.onBack()
        go.onClick()
        runCurrent()
        assertFalse(permits.captured())
        coVerify(exactly = 1) { select.selectIfAllowed(any(), any(), any()) }
        verify(exactly = 1) { router.back() }
        verify(exactly = 0) { router.custom(any()) }
    }

    private fun TestScope.existingLedger(
        select: SelectWalletAccountUseCase,
        router: NavigationRouter,
    ): LedgerHandshakeVM {
        val pairing = mockk<PairLedgerDeviceUseCase> {
            coEvery { this@mockk.invoke(any(), any()) } returns
                PairLedgerDeviceResult.AlreadyAdded(mockk(relaxed = true))
        }
        val vm = vm(pairing, select, navigationRouter = router)
        collect(vm)
        vm.display(WalletActionOrigin("ledger", 4L) { true })
        runCurrent()
        return vm
    }
}
