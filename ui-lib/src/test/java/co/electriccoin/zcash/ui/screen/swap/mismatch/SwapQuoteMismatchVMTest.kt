package co.electriccoin.zcash.ui.screen.swap.mismatch

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuoteMismatchType
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.coVerify
import io.mockk.coEvery
import io.mockk.every
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.SelectedAccountUUIDProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.screen.swap.SwapReport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlin.test.assertFalse
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class SwapQuoteMismatchVMTest {
    private val navigationRouter = mockk<NavigationRouter>(relaxed = true)
    private val sendEmailUseCase = mockk<SendEmailUseCase>(relaxed = true)

    private val visit = ScreenVisit()
    private var revision = 0L
    private val selection = mockk<SelectedAccountUUIDProvider> {
        every { this@mockk.revision } answers { this@SwapQuoteMismatchVMTest.revision }
    }
    private val args =
        SwapQuoteMismatchArgs(
            provider = "near",
            mode = SwapMode.EXACT_OUTPUT,
            originTokenTicker = "zec",
            originChainTicker = "zec",
            destinationTokenTicker = "usdc",
            destinationChainTicker = "arb",
            mismatchType = SwapQuoteMismatchType.OUTPUT_AMOUNT,
            depositAddress = "deposit-address"
        )

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun rendersTheGenericMismatchCopy() {
        val state = state()

        assertEquals(stringRes(R.string.swap_mismatch_title), state.title)
        assertEquals(
            listOf(
                stringRes(R.string.swap_mismatch_msg_1),
                stringRes(R.string.swap_mismatch_msg_2),
                stringRes(R.string.swap_mismatch_msg_3)
            ),
            state.paragraphs
        )
        assertEquals(stringRes(R.string.swap_mismatch_goBack), state.goBackButton.text)
        assertEquals(stringRes(R.string.send_report), state.reportButton.text)
    }

    @Test
    fun dismissalOnlyTargetsTheCurrentEntry() {
        val sheet = state()
        sheet.goBackButton.onClick()
        sheet.onBack()
        verify(exactly = 2) { navigationRouter.custom(any()) }
        verify(exactly = 0) { navigationRouter.back() }
        coVerify(exactly = 0) { sendEmailUseCase.shareMismatch(any(), any()) }
    }

    @Test
    fun onlySuccessfulReportsDismissAndAnAccountChangePreventsRetry() = runTest {
        val vm = vm()
        val report = state(vm).reportButton.onClick
        coEvery { sendEmailUseCase.shareMismatch(args, any()) } returns false
        report()
        runCurrent()
        assertEquals(SwapReport.Status.FAILED, vm.status.value)
        assertEquals(stringRes(R.string.private_swap_report_failed), state(vm).paragraphs.first())
        verify(exactly = 0) { navigationRouter.custom(any()) }
        coEvery { sendEmailUseCase.shareMismatch(args, any()) } returns true
        report()
        runCurrent()
        revision++
        report()
        runCurrent()
        coVerify(exactly = 2) { sendEmailUseCase.shareMismatch(args, any()) }
        verify(exactly = 1) { navigationRouter.custom(any()) }
    }

    @Test
    fun leavingDuringPreparationCancelsTheHandoffAndRepeatedTapsDoNotDuplicateIt() = runTest {
        val ready = CompletableDeferred<Unit>()
        coEvery { sendEmailUseCase.shareMismatch(args, any()) } coAnswers {
            val allowed = secondArg<() -> Boolean>()
            ready.await()
            assertFalse(allowed())
            true
        }
        val vm = vm()
        val report = state(vm).reportButton.onClick
        report()
        report()
        runCurrent()
        assertEquals(SwapReport.Status.PREPARING, vm.status.value)
        visit.end()
        ready.complete(Unit)
        runCurrent()
        coVerify(exactly = 1) { sendEmailUseCase.shareMismatch(args, any()) }
        verify(exactly = 0) { navigationRouter.custom(any()) }
        verify(exactly = 0) { navigationRouter.back() }
    }

    private fun state(vm: SwapQuoteMismatchVM = vm()) = vm.state("mismatch", visit, vm.status.value)

    private fun vm() = SwapQuoteMismatchVM(
        args, navigationRouter, sendEmailUseCase, AppAccessSession().apply { unlock() }, selection, WalletWriteAccess(),
    )
}
