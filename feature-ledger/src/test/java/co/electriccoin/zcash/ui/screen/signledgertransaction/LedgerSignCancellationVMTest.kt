package co.electriccoin.zcash.ui.screen.signledgertransaction

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ledger.R
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.LedgerSigningState
import co.electriccoin.zcash.ui.common.model.LedgerIssue
import co.electriccoin.zcash.ui.common.usecase.CancelLedgerSigningUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToLedgerRepairUseCase
import co.electriccoin.zcash.ui.common.usecase.StartLedgerSigningUseCase
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import co.electriccoin.zcash.ui.design.R as DesignR

@OptIn(ExperimentalCoroutinesApi::class)
class LedgerSignCancellationVMTest {
    private val dispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun refusedBackKeepsACanceledSheetClosableWithoutRestartingSigning() =
        runTest(dispatcher) {
            val signingState = MutableStateFlow<LedgerSigningState?>(null)
            val entryId = "sign"
            val entry = mockk<NavBackStackEntry> { every { id } returns entryId }
            val origin = ActiveNavigationEntry(entryId, null, foregroundActivation = 1)
            val active = MutableStateFlow<ActiveNavigationEntry?>(origin)
            val commands = mutableListOf<NavigationCommand.ForEntry>()
            val router = mockk<NavigationRouter>(relaxed = true) {
                every { activeEntry } returns active
                every { custom(any()) } answers {
                    val build = firstArg<(NavBackStackEntry?) -> NavigationCommand?>()
                    commands += assertIs<NavigationCommand.ForEntry>(build(entry))
                }
            }
            val startLedgerSigning = mockk<StartLedgerSigningUseCase>()
            every { startLedgerSigning(entryId) } answers { signingState.value = LedgerSigningState.Scanning }
            val cancelLedgerSigning = mockk<CancelLedgerSigningUseCase> {
                every { invoke(navigateBack = false) } answers {
                    signingState.value = null
                    true
                }
            }
            val repair = mockk<NavigateToLedgerRepairUseCase>()
            val repairPermits = mutableListOf<() -> Boolean>()
            var canceledRepairs = 0
            coEvery { repair(entryId, any()) } coAnswers {
                repairPermits += secondArg<() -> Boolean>()
                try {
                    awaitCancellation()
                } finally {
                    canceledRepairs++
                }
            }
            val vm =
                vm(
                    signingState = signingState,
                    startLedgerSigning = startLedgerSigning,
                    cancelLedgerSigning = cancelLedgerSigning,
                    navigateToLedgerRepair = repair,
                    navigationRouter = router,
                    sourceEntryId = entryId,
                )
            collect(vm)
            runCurrent()
            vm.onPermissionsGranted()
            runCurrent()
            assertEquals(LedgerSigningState.Scanning, signingState.value)

            signingState.value = LedgerSigningState.Failed(LedgerIssue.unbound)
            runCurrent()
            val repairIssue = assertIs<LedgerSignContent.Issue>(assertNotNull(vm.state.value).content)
            assertNotNull(repairIssue.primary).onClick()
            runCurrent()
            assertTrue(repairPermits.single().invoke())

            active.value = origin.copy(hostResumed = false, foregroundActivation = 2)
            active.value = origin.copy(foregroundActivation = 3)
            assertFalse(repairPermits.single().invoke())
            assertNotNull(repairIssue.primary).onClick()
            assertNotNull(repairIssue.primary).onClick()
            runCurrent()
            assertEquals(2, repairPermits.size)
            assertEquals(1, canceledRepairs)
            assertTrue(repairPermits.last().invoke())

            assertNotNull(vm.state.value).cancelButton.onClick()
            runCurrent()
            assertFalse(repairPermits.last().invoke())
            assertEquals(2, canceledRepairs)
            val refusedBack = commands.single()
            assertEquals(NavigationCommand.Back, refusedBack.buildCommand())
            active.value = origin.copy(hostResumed = false, foregroundActivation = 4)
            refusedBack.acknowledge(false)
            runCurrent()

            active.value = origin.copy(foregroundActivation = 5)
            vm.onPermissionsGranted()
            runCurrent()
            assertFalse(repairPermits.last().invoke())
            verify(exactly = 1) { startLedgerSigning(entryId) }
            assertNull(signingState.value)
            assertFalse(vm.acceptsDeviceCallback())
            val retainedSheet = assertNotNull(vm.state.value)
            val content = assertIs<LedgerSignContent.Issue>(retainedSheet.content)
            assertEquals(R.string.ledger_sign_canceled_title, content.title.resourceId())
            assertNull(content.primary)
            assertEquals(DesignR.string.general_close, retainedSheet.cancelButton.text.resourceId())
            assertTrue(retainedSheet.cancelButton.isEnabled)

            retainedSheet.onBack()
            runCurrent()
            assertEquals(2, commands.size)
            val retriedBack = commands.last()
            assertTrue(retriedBack.isStillAllowed())
            assertEquals(NavigationCommand.Back, retriedBack.buildCommand())
            retriedBack.acknowledge(true)
            runCurrent()
            verify(exactly = 1) { cancelLedgerSigning(navigateBack = false) }
        }
}
