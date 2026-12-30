package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.TransactionId
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationCommand
import androidx.navigation.NavBackStackEntry
import kotlin.test.assertIs
import kotlin.test.assertNull
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.Transaction
import co.electriccoin.zcash.ui.common.repository.TransactionMetadata
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import co.electriccoin.zcash.ui.screen.send.Send
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertFalse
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
        assertFalse(detail.copy(memos = null).canSendAgain)
        assertTrue(detail.copy(memos = listOf("reference")).canSendAgain)
        assertTrue(detail.canSendAgain)
        val referenced = detail.copy(transaction = payment.copy(memoCount = 1))
        assertFalse(referenced.canSendAgain)
        assertTrue(referenced.copy(memos = listOf("reference")).canSendAgain)
        val partial = detail.copy(transaction = payment.copy(memoCount = 2), memos = listOf("one"))
        assertFalse(partial.canSendAgain)
        assertFalse(partial.copy(memos = listOf("one", "two")).canSendAgain)
        val public = detail.copy(recipient = WalletAddress.Transparent.new("u"))
        assertTrue(public.canSendAgain)
        assertFalse(public.copy(memos = listOf("private")).canSendAgain)
        val selected = MutableStateFlow<List<WalletAccount>?>(listOf(owner))
        val rows = MutableStateFlow<List<Transaction>?>(null)
        val accounts = mockk<AccountDataSource> {
            every { allAccounts } returns selected
            every { selectionRevision } returns 0L
            coEvery { getSelectedAccount() } answers { checkNotNull(selected.value).single() }
        }
        val repository = mockk<TransactionRepository> { every { transactions } returns rows }
        every { repository.stillContains(payment) } answers { rows.value?.contains(payment) == true }
        val prefill = mockk<PrefillSendUseCase>(relaxed = true)
        val router = mockk<NavigationRouter>(relaxed = true)
        val commands = mutableListOf<(NavBackStackEntry?) -> NavigationCommand?>()
        every { router.custom(capture(commands)) } returns Unit
        val again = SendTransactionAgainUseCase(
            prefill, router, RejectIfSelectedAccountCannotSpendUseCase(accounts, mockk()), accounts, repository
        )
        again(detail, "detail") { true }
        rows.value = listOf(payment)
        selected.value = listOf(EditAccountFixtures.keystone(isSelected = true))
        again(detail, "detail") { true }
        selected.value = listOf(owner)
        again(detail, "detail") { false }
        again(detail.copy(memos = listOf("one", "two")), "detail") { true }
        verify(exactly = 0) { prefill.requestFromTransactionDetail(any()) }
        assertTrue(commands.isEmpty())
        again(detail, "detail") { true }
        val active = mockk<NavBackStackEntry> { every { id } returns "detail" }
        val removed = assertIs<NavigationCommand.FromEntry>(commands.single()(active))
        rows.value = emptyList()
        assertNull(removed.resolve(active))
        commands.clear()
        rows.value = listOf(payment)
        repeat(2) { again(detail, "detail") { true } }
        val entry = mockk<NavBackStackEntry> { every { id } returns "detail" }
        val first = assertIs<NavigationCommand.FromEntry>(commands.first()(entry))
        val second = assertIs<NavigationCommand.FromEntry>(commands.last()(entry))
        verify(exactly = 0) { prefill.requestFromTransactionDetail(any()) }
        val forward = assertIs<NavigationCommand.Forward>(first.resolve(entry))
        assertTrue(assertIs<Send>(forward.routes.single()).isScanZip321Enabled)
        assertNull(second.resolve(mockk { every { id } returns "send" }))
        verify(exactly = 1) { prefill.requestFromTransactionDetail(detail) }
    }
}
