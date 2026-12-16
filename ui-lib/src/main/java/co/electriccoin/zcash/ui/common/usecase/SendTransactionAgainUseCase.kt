package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.repository.Transaction
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import co.electriccoin.zcash.ui.screen.send.Send
import kotlinx.coroutines.flow.first

class SendTransactionAgainUseCase(
    private val prefillSendUseCase: PrefillSendUseCase,
    private val navigationRouter: NavigationRouter,
    private val rejectIfSelectedAccountCannotSpend: RejectIfSelectedAccountCannotSpendUseCase,
    private val accounts: AccountDataSource,
    private val transactions: TransactionRepository,
) {
    /**
     * An account that cannot spend gets the unsupported-operation error instead of a prefilled send
     * form.
     */
    suspend operator fun invoke(value: DetailedTransactionData, isCurrent: () -> Boolean = { true }) {
        if (!value.canSendAgain || !isCurrent()) return
        if (rejectIfSelectedAccountCannotSpend() || !stillSelected(value.transaction) || !isCurrent()) return
        prefillSendUseCase.requestFromTransactionDetail(value)
        navigationRouter.forward(
            Send(
                isScanZip321Enabled = false
            )
        )
    }

    private suspend fun stillSelected(payment: Transaction): Boolean {
        val revision = accounts.selectionRevision
        val current = transactions.transactions.first()?.find { it.id == payment.id }
        val selected = accounts.allAccounts.value?.singleOrNull { it.isSelected } ?: return false
        return current == payment && revision == accounts.selectionRevision &&
            selected.sdkAccount.accountUuid == payment.accountUuid && selected.isSpendable
    }
}
