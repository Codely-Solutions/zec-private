package co.electriccoin.zcash.ui.screen.transactionprogress

import androidx.lifecycle.viewModelScope
import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ExactInputSwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.RegularTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.common.usecase.SubmissionProgressStore
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.transactiondetail.TransactionDetailArgs
import co.electriccoin.zcash.ui.screen.transactionhistory.ActivityHistoryArgs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class TransactionProgressAccessTest {
    private fun account(seed: Byte) = mockk<ZodlAccount> {
        every { isSelected } returns true
        every { sdkAccount.accountUuid } returns AccountUuid.new(ByteArray(16) { seed })
    }

    @Test
    fun restoredScreenWithoutAnIdCannotDisplayOrDiscardAnotherPayment() = runTest {
        val accounts = mockk<AccountDataSource>()
        val owner = account(1)
        every { accounts.allAccounts } returns MutableStateFlow(listOf(owner))
        every { accounts.selectionRevision } returns 1L
        every { accounts.selectionChecks } returns kotlinx.coroutines.flow.flowOf(Unit)
        val submissions = SubmissionProgressStore(accounts, WalletWriteAccess())
        val current = assertNotNull(submissions.begin(mockk<ShieldTransactionProposal>()))
        val result = SubmitResult.Partial(listOf("another payment"), listOf("pending"))
        current.record(result)
        val vm = TransactionProgressVM(
            mockk(), mockk(), submissions, BoundTransactionProgressArgs(null), mockk(relaxed = true),
            synchronizerProvider = mockk { every { synchronizer } returns MutableStateFlow(null) },
            access = AppAccessSession().apply { unlock() },
        )
        val shown = assertNotNull(vm.state(ScreenVisit(), "progress").first())
        assertNull(shown.middleButton)
        assertNull(shown.secondaryButton)
        assertTrue(assertNotNull(shown.transactionIds).isEmpty())
        shown.onBack()
        assertTrue(submissions.ownsResult(current.id, result))
    }

    @Test
    fun submittedPaymentStillOpensItsOwnTransaction() = runTest {
        val accounts = mockk<AccountDataSource>()
        every { accounts.allAccounts } returns MutableStateFlow(listOf(account(1)))
        every { accounts.selectionRevision } returns 1L
        every { accounts.selectionChecks } returns kotlinx.coroutines.flow.flowOf(Unit)
        val submissions = SubmissionProgressStore(accounts, WalletWriteAccess())
        val send = mockk<RegularTransactionProposal> { every { destination.address } returns "u1fixture" }
        val progress = assertNotNull(submissions.begin(send))
        progress.record(SubmitResult.Success(listOf("payment-id")))
        val entry = mockk<NavBackStackEntry> { every { id } returns "progress" }
        val commands = mutableListOf<(NavBackStackEntry?) -> NavigationCommand?>()
        val router = mockk<NavigationRouter>()
        every { router.custom(capture(commands)) } returns Unit
        val vm = TransactionProgressVM(
            mockk(), mockk(), submissions, BoundTransactionProgressArgs(progress.id), router,
            synchronizerProvider = mockk { every { synchronizer } returns MutableStateFlow(null) },
            access = AppAccessSession().apply { unlock() },
        )
        val shown = assertNotNull(vm.state(ScreenVisit(), entry.id).first())
        assertEquals(stringRes(R.string.private_transfer_submitted), shown.title)
        val receipt = assertNotNull(shown.middleButton)
        assertEquals(stringRes(R.string.send_viewTransaction), receipt.text)
        receipt.onClick()
        val command = commands.single()(entry) as NavigationCommand.FromEntry
        val exit = command.resolve(entry) as NavigationCommand.ReplaceAll
        assertEquals(TransactionDetailArgs("payment-id"), exit.routes.single())
    }

    @Test
    fun failedSelectionWithUnchangedRowsRetiresTheResultAndLeavesAnActivityExit() = runTest {
        val accounts = mockk<AccountDataSource>()
        every { accounts.allAccounts } returns MutableStateFlow(listOf(account(1)))
        val revision = MutableStateFlow(1L)
        every { accounts.selectionRevision } answers { revision.value }
        every { accounts.selectionChecks } returns revision.map { Unit }
        val submissions = SubmissionProgressStore(accounts, WalletWriteAccess())
        val send = mockk<RegularTransactionProposal> { every { destination.address } returns "u1fixture" }
        val progress = assertNotNull(submissions.begin(send))
        progress.record(SubmitResult.Success(listOf("payment-id")))
        val entry = mockk<NavBackStackEntry> { every { id } returns "progress" }
        val commands = mutableListOf<(NavBackStackEntry?) -> NavigationCommand?>()
        val router = mockk<NavigationRouter>()
        every { router.custom(capture(commands)) } returns Unit
        val vm = TransactionProgressVM(
            mockk(), mockk(), submissions, BoundTransactionProgressArgs(progress.id), router,
            synchronizerProvider = mockk { every { synchronizer } returns MutableStateFlow(null) },
            access = AppAccessSession().apply { unlock() },
        )
        var state: TransactionProgressState? = null
        backgroundScope.launch { vm.state(ScreenVisit(), entry.id).collect { state = it } }
        testScheduler.runCurrent()
        val shown = assertNotNull(state)
        assertNotNull(shown.middleButton)
        revision.value++
        testScheduler.runCurrent()
        shown.onBack()
        assertTrue(commands.isEmpty())
        val unavailable = assertNotNull(state)
        assertNull(unavailable.middleButton)
        assertTrue(assertNotNull(unavailable.transactionIds).isEmpty())
        unavailable.onBack()
        val command = commands.single()(entry) as NavigationCommand.FromEntry
        val exit = command.resolve(entry) as NavigationCommand.ReplaceAll
        assertEquals(ActivityHistoryArgs, exit.routes.single())
    }

    @Test
    fun pendingSwapHasOneActivityExitAndQueuedDetailsExpireOnLockOrPause() = runTest {
        val accounts = mockk<AccountDataSource>()
        every { accounts.allAccounts } returns MutableStateFlow(listOf(account(1)))
        every { accounts.selectionRevision } returns 1L
        every { accounts.selectionChecks } returns kotlinx.coroutines.flow.flowOf(Unit)
        val submissions = SubmissionProgressStore(accounts, WalletWriteAccess())
        val access = AppAccessSession().apply { unlock() }
        val entry = mockk<NavBackStackEntry> { every { id } returns "progress" }
        val commands = mutableListOf<(NavBackStackEntry?) -> NavigationCommand?>()
        val router = mockk<NavigationRouter>()
        every { router.custom(capture(commands)) } returns Unit
        for (result in listOf(SubmitResult.GrpcFailure(listOf("id")), SubmitResult.Success(listOf("id")))) {
            val progress = assertNotNull(submissions.begin(mockk<ExactInputSwapTransactionProposal>()))
            progress.record(result)
            val vm = TransactionProgressVM(
                mockk(), mockk(), submissions, BoundTransactionProgressArgs(progress.id), router,
                synchronizerProvider = mockk { every { synchronizer } returns MutableStateFlow(null) },
                access = access,
            )
            suspend fun tap(visit: ScreenVisit): NavigationCommand.FromEntry {
                val shown = assertNotNull(vm.state(visit, entry.id).first())
                val primary = assertNotNull(shown.primaryButton)
                if (result is SubmitResult.GrpcFailure) {
                    assertEquals(stringRes(R.string.private_progress_open_activity), primary.text)
                    assertNull(shown.secondaryButton)
                    assertNull(shown.middleButton)
                }
                primary.onClick()
                return commands.last()(entry) as NavigationCommand.FromEntry
            }
            val visit = ScreenVisit()
            val paused = tap(visit)
            visit.end()
            assertNull(paused.resolve(entry))
            val locked = tap(ScreenVisit())
            access.lock()
            access.unlock()
            assertNull(locked.resolve(entry))
            assertTrue(submissions.ownsResult(progress.id, result))
            val command = tap(ScreenVisit()).resolve(entry) as NavigationCommand.ReplaceAll
            val expected = if (result is SubmitResult.Success) TransactionDetailArgs("id") else ActivityHistoryArgs
            assertEquals(expected, command.routes.single())
            assertFalse(submissions.canShow(progress.id))
        }
    }

    @Test
    fun previousProgressCannotCopyOrShareAfterLossOfAccess() = runTest {
        val original = account(1)
        val selected = MutableStateFlow<List<WalletAccount>?>(listOf(original))
        var revision = 0L
        val accounts = mockk<AccountDataSource> {
            every { allAccounts } returns selected
            every { selectionRevision } answers { revision }
            every { selectionChecks } returns kotlinx.coroutines.flow.flowOf(Unit)
        }
        val access = AppAccessSession().apply { unlock() }
        val writes = WalletWriteAccess()
        val submissions = SubmissionProgressStore(accounts, writes)
        val progress = assertNotNull(submissions.begin(mockk<ShieldTransactionProposal>()))
        val result = SubmitResult.Partial(listOf("example"), listOf("pending"))
        progress.record(result)
        val copy = mockk<CopyToClipboardUseCase>(relaxed = true)
        val share = mockk<SendEmailUseCase>()
        var permits: (() -> Boolean)? = null
        coEvery { share(result, any()) } answers {
            val retry = permits != null
            permits = secondArg()
            retry
        }
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val vm = TransactionProgressVM(
                share, copy, submissions, BoundTransactionProgressArgs(progress.id), mockk(),
                synchronizerProvider = mockk { every { synchronizer } returns MutableStateFlow(null) },
                access = access,
            )
            try {
                val visit = ScreenVisit()
                var state: TransactionProgressState? = null
                val collection = backgroundScope.launch { vm.state(visit, "progress").collect { state = it } }
                testScheduler.runCurrent()
                val shown = assertNotNull(state)
                val copyIds = assertNotNull(shown.middleButton).onClick
                val report = assertNotNull(shown.secondaryButton).onClick
                copyIds()
                report()
                testScheduler.runCurrent()
                val retry = assertNotNull(state?.secondaryButton)
                assertEquals(stringRes(R.string.error_retry_share), retry.text)
                retry.onClick()
                testScheduler.runCurrent()
                assertEquals(stringRes(R.string.error_share_diagnostics), state?.secondaryButton?.text)
                assertTrue(assertNotNull(permits).invoke())

                selected.value = listOf(account(2))
                copyIds()
                report()
                assertFalse(assertNotNull(permits).invoke())
                testScheduler.runCurrent()
                val unavailable = assertNotNull(state)
                assertTrue(assertNotNull(unavailable.transactionIds).isEmpty())
                assertNull(unavailable.secondaryButton)
                selected.value = listOf(original)
                access.lock()
                access.unlock()
                copyIds()
                report()
                testScheduler.runCurrent()
                verify(exactly = 1) { copy("example") }
                coVerify(exactly = 2) { share(result, any()) }

                val beforeLeaving = assertNotNull(state?.middleButton)
                visit.end()
                collection.cancel()
                beforeLeaving.onClick()
                verify(exactly = 1) { copy("example") }
                assertTrue(submissions.ownsResult(progress.id, result))
                // Storage changed before the account rows caught up.
                revision++
                assertFalse(submissions.ownsResult(progress.id, result))
                revision++
                assertFalse(submissions.canShow(progress.id))
                val fresh = assertNotNull(submissions.begin(mockk<ShieldTransactionProposal>()))
                fresh.record(result)
                assertTrue(submissions.ownsResult(fresh.id, result))
                writes.beginReset()
                assertFalse(submissions.ownsResult(fresh.id, result))
            } finally {
                vm.viewModelScope.cancel()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }
}
