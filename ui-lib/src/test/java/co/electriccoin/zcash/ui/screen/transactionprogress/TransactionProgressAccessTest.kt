package co.electriccoin.zcash.ui.screen.transactionprogress

import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.ScreenVisit
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.common.usecase.SubmissionProgressStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
        val submissions = SubmissionProgressStore(accounts, WalletWriteAccess())
        val current = assertNotNull(submissions.begin(mockk<ShieldTransactionProposal>()))
        val result = SubmitResult.Partial(listOf("another payment"), listOf("pending"))
        current.record(result)
        val vm = TransactionProgressVM(
            mockk(), mockk(), submissions, BoundTransactionProgressArgs(null), mockk(relaxed = true),
            synchronizerProvider = mockk { every { synchronizer } returns MutableStateFlow(null) },
            access = AppAccessSession().apply { unlock() },
        )
        val shown = assertNotNull(vm.state(ScreenVisit()).first())
        assertNull(shown.middleButton)
        assertNull(shown.secondaryButton)
        assertTrue(assertNotNull(shown.transactionIds).isEmpty())
        shown.onBack()
        assertTrue(submissions.ownsResult(current.id, result))
    }

    @Test
    fun previousProgressCannotCopyOrShareAfterLossOfAccess() = runTest {
        val original = account(1)
        val selected = MutableStateFlow<List<WalletAccount>?>(listOf(original))
        var revision = 0L
        val accounts = mockk<AccountDataSource> {
            every { allAccounts } returns selected
            every { selectionRevision } answers { revision }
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
            permits = secondArg()
            true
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
                val collection = backgroundScope.launch { vm.state(visit).collect { state = it } }
                testScheduler.runCurrent()
                val shown = assertNotNull(state)
                val copyIds = assertNotNull(shown.middleButton).onClick
                val report = assertNotNull(shown.secondaryButton).onClick
                copyIds()
                report()
                testScheduler.runCurrent()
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
                coVerify(exactly = 1) { share(result, any()) }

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
