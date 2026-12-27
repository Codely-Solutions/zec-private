package co.electriccoin.zcash.ui.screen.scankeystone.viewmodel

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.repository.KeystoneFirmwareBelowMinimumException
import co.electriccoin.zcash.ui.common.usecase.ParseKeystonePCZTUseCase
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import io.mockk.coVerify
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import co.electriccoin.zcash.ui.common.usecase.ParseKeystoneQrResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class KeystoneScanOwnershipTest {
    @Test
    fun expiryWhileCameraIsIdleRetiresScannerAndRejectsLaterFrames() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            var valid = true
            val parser = mockk<ParseKeystonePCZTUseCase> {
                every { isCurrent("approved") } answers { valid }
            }
            val vm = ScanKeystonePCZTViewModel(parser, mockk(), "approved", "scan")
            val states = mutableListOf<Boolean>()
            backgroundScope.launch { vm.unavailable.toList(states) }
            runCurrent()
            valid = false
            testScheduler.advanceTimeBy(1_001)
            kotlin.test.assertEquals(listOf(false, true), states)
            vm.onScanned("late", ScreenVisit())
            runCurrent()
            coVerify(exactly = 0) { parser.scanApproved(any(), any(), any(), any()) }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun expiryDuringParsingIgnoresLateProgress() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            var valid = true
            val result = CompletableDeferred<ParseKeystoneQrResult>()
            val parser = mockk<ParseKeystonePCZTUseCase> {
                every { isCurrent("approved") } answers { valid }
                coEvery { scanApproved(any(), "approved", "scan", any()) } coAnswers { result.await() }
            }
            val vm = ScanKeystonePCZTViewModel(parser, mockk(), "approved", "scan")
            val states = mutableListOf<Boolean>()
            backgroundScope.launch { vm.unavailable.toList(states) }
            vm.onScanned("partial", ScreenVisit())
            runCurrent()
            coVerify(exactly = 1) { parser.scanApproved(any(), any(), any(), any()) }
            valid = false
            testScheduler.advanceTimeBy(1_001)
            kotlin.test.assertEquals(listOf(false, true), states)
            result.complete(ParseKeystoneQrResult(50, false))
            runCurrent()
            assertNull(vm.state.value.progress)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun firmwareErrorCanReplaceOnlyTheOriginalScannerAndPayment() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val pending = slot<(NavBackStackEntry?) -> NavigationCommand?>()
            val router = mockk<NavigationRouter> { every { custom(capture(pending)) } returns Unit }
            val entry = mockk<NavBackStackEntry> { every { id } returns "scan" }
            val errors = NavigateToErrorUseCase(router)
            var valid = true
            val parser = mockk<ParseKeystonePCZTUseCase> {
                every { isCurrent("approved") } answers { valid }
                coEvery { scanApproved(any(), "approved", "scan", any()) } throws
                    KeystoneFirmwareBelowMinimumException(null)
            }
            val vm = ScanKeystonePCZTViewModel(parser, errors, "approved", "scan")
            fun scan(visit: ScreenVisit): NavigationCommand.FromEntry {
                vm.onScanned("synthetic", visit)
                runCurrent()
                return assertIs<NavigationCommand.FromEntry>(pending.captured(entry))
            }
            val visit = ScreenVisit()
            val stale = scan(visit)
            visit.end()
            assertNull(stale.resolve(entry))
            val revoked = scan(ScreenVisit())
            valid = false
            assertNull(revoked.resolve(entry))
            valid = true
            val route = assertIs<NavigationCommand.Replace>(scan(ScreenVisit()).resolve(entry))
            assertIs<ErrorArgs.KeystoneFirmwareUpdateRequired>(errors.take(route.routes.single()))
        } finally {
            Dispatchers.resetMain()
        }
    }
}
