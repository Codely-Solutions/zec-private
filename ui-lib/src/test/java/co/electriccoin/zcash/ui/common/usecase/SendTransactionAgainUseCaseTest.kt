package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import io.mockk.Called
import io.mockk.coEvery
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class SendTransactionAgainUseCaseTest {
    @Test
    fun anAmbiguousHistoricalPaymentCannotPrefillOrOpenSend() = runTest {
        val router = mockk<NavigationRouter>(relaxed = true)
        val prefill = mockk<PrefillSendUseCase>(relaxed = true)
        val accounts = mockk<AccountDataSource>()
        val again = SendTransactionAgainUseCase(
            prefill, router, mockk(), accounts, AppAccessSession().apply { unlock() }, WalletWriteAccess(),
        )

        again(mockk { every { canSendAgain } returns false }, "detail")

        verify { prefill wasNot Called }
        verify { router wasNot Called }
    }

    @Test
    fun aCoveredDetailCannotPrefillOrOpenSendAfterAccountLookup() = verifyChangedDetail(covered = true)

    @Test
    fun aReplacedPaymentCannotPrefillOrOpenSendAfterAccountLookup() = verifyChangedDetail(covered = false)

    private fun verifyChangedDetail(covered: Boolean) = runTest {
        val entry = "transaction-detail"
        val active = MutableStateFlow(ActiveNavigationEntry(entry, null))
        val router = mockk<NavigationRouter>(relaxed = true) {
            every { activeEntry } returns active
        }
        val sender = EditAccountFixtures.zodl()
        val lookupStarted = CompletableDeferred<Unit>()
        val allowLookup = CompletableDeferred<Unit>()
        val accounts = mockk<AccountDataSource> {
            every { allAccounts } returns MutableStateFlow(listOf(sender))
            coEvery { getSelectedAccount() } coAnswers {
                lookupStarted.complete(Unit)
                allowLookup.await()
                sender
            }
        }
        val prefill = mockk<PrefillSendUseCase>(relaxed = true)
        val sendAgain = SendTransactionAgainUseCase(
            prefill, router, RejectIfSelectedAccountCannotSpendUseCase(accounts, mockk()),
            accounts, AppAccessSession().apply { unlock() }, WalletWriteAccess(),
        )
        val detail = mockk<DetailedTransactionData> {
            every { canSendAgain } returns true
            every { transaction } returns mockk { every { accountUuid } returns sender.sdkAccount.accountUuid }
        }

        var current = true
        val pending = launch { sendAgain(detail, entry) { current } }
        lookupStarted.await()
        if (covered) active.value = ActiveNavigationEntry("scanner", null) else current = false
        allowLookup.complete(Unit)
        pending.join()

        verify { prefill wasNot Called }
        verify(atLeast = 1) { router.activeEntry }
        confirmVerified(router)
    }
}
