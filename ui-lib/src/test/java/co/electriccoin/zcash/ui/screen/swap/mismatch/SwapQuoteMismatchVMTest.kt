package co.electriccoin.zcash.ui.screen.swap.mismatch

import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuoteMismatchType
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * [SwapQuoteMismatchVM] renders the generic mismatch copy (no technical detail reaches the UI), sends
 * the technical report by email from the Report button, and dismisses the sheet in both cases.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SwapQuoteMismatchVMTest {
    private val entry = MutableStateFlow<ActiveNavigationEntry?>(ActiveNavigationEntry("mismatch", null))
    private val navigationRouter = mockk<NavigationRouter>(relaxed = true) {
        every { activeEntry } returns entry
        every { pendingNavigation } returns null
    }
    private val sendEmailUseCase = mockk<SendEmailUseCase>(relaxed = true)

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
        val state = vm().state.value

        assertNotNull(state)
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
    fun goBackDismissesTheSheet() {
        vm()
            .state.value!!
            .goBackButton
            .onClick()

        verify(exactly = 1) { navigationRouter.custom(any()) }
        coVerify(exactly = 0) { sendEmailUseCase(ofType<SwapQuoteMismatchArgs>(), any()) }
    }

    @Test
    fun onBackDismissesTheSheet() {
        vm().state.value!!.onBack()

        verify(exactly = 1) { navigationRouter.custom(any()) }
    }

    @Test
    fun reportSendsTheTechnicalDetailByEmailAndDismissesTheSheet() =
        runTest {
            coEvery { sendEmailUseCase(args, any()) } returns true
            vm()
                .state.value!!
                .reportButton
                .onClick()

            coVerify(exactly = 1) { sendEmailUseCase(args, any()) }
            verify(exactly = 1) { navigationRouter.custom(any()) }
        }

    @Test
    fun oldCallbackCannotBorrowAnotherEntryOrShareAfterBack() {
        val state = assertNotNull(vm().state.value)
        entry.value = ActiveNavigationEntry("different-dialog", null)
        state.reportButton.onClick()
        entry.value = ActiveNavigationEntry("mismatch", null)
        state.onBack()
        state.reportButton.onClick()

        verify(exactly = 1) { navigationRouter.custom(any()) }
        coVerify(exactly = 0) { sendEmailUseCase(args, any()) }
    }

    @Test
    fun aRetainedReportCannotUseALaterVisitToTheSameDialog() {
        val vm = vm()
        val retained = assertNotNull(vm.state.value).reportButton.onClick

        entry.value = ActiveNavigationEntry("covering-screen", null, foregroundActivation = 1)
        entry.value = ActiveNavigationEntry("mismatch", null, foregroundActivation = 2)
        retained()
        coVerify(exactly = 0) { sendEmailUseCase(args, any()) }

        assertNotNull(vm.state.value).reportButton.onClick()
        coVerify(exactly = 1) { sendEmailUseCase(args, any()) }
    }

    private fun vm() =
        SwapQuoteMismatchVM(
            args = args,
            sourceEntryId = "mismatch",
            navigationRouter = navigationRouter,
            sendEmailUseCase = sendEmailUseCase,
            appAccessSession = AppAccessSession().apply { unlock() },
            walletWriteAccess = WalletWriteAccess(),
        )
}
