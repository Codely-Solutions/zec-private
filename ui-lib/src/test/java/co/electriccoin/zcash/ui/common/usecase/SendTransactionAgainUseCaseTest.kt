package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.TransactionId
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.Transaction
import co.electriccoin.zcash.ui.common.repository.TransactionMetadata
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertTrue

class SendTransactionAgainUseCaseTest {
    @Test
    fun onlyTheCurrentPaymentOnTheSameAccountCanPrefillSend() = runTest {
        val owner = EditAccountFixtures.zodl()
        val payment = SendTransaction.Success(
            TransactionId.new(ByteArray(32)), Zatoshi(100_000), Instant.EPOCH, 0, Zatoshi(10_000),
            emptyList(), mockk(), "u", owner.sdkAccount.accountUuid, canRepeatPayment = true
        )
        val detail = DetailedTransactionData(
            payment, emptyList(), null, TransactionMetadata(false, true, null, null), null,
            mockk(), mockk { every { address } returns "u" }
        )
        assertTrue(detail.canSendAgain)
        val selected = MutableStateFlow<List<WalletAccount>?>(listOf(owner))
        val rows = MutableStateFlow<List<Transaction>?>(null)
        val accounts = mockk<AccountDataSource> {
            every { allAccounts } returns selected
            every { selectionRevision } returns 0L
            coEvery { getSelectedAccount() } answers { checkNotNull(selected.value).single() }
        }
        val repository = mockk<TransactionRepository> { every { transactions } returns rows }
        val prefill = mockk<PrefillSendUseCase>(relaxed = true)
        val router = mockk<NavigationRouter>(relaxed = true)
        val again = SendTransactionAgainUseCase(
            prefill, router, RejectIfSelectedAccountCannotSpendUseCase(accounts, mockk()), accounts, repository
        )
        again(detail)
        rows.value = listOf(payment)
        selected.value = listOf(EditAccountFixtures.keystone(isSelected = true))
        again(detail)
        selected.value = listOf(owner)
        again(detail) { false }
        verify(exactly = 0) { prefill.requestFromTransactionDetail(any()) }
        verify(exactly = 0) { router.forward(*anyVararg()) }
        again(detail)
        verify(exactly = 1) { prefill.requestFromTransactionDetail(detail) }
        verify(exactly = 1) { router.forward(*anyVararg()) }
    }
}
