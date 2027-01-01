package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.TransactionId
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.repository.TransactionNoteOwner
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class FixEnhancementUseCase(
    private val synchronizers: SynchronizerProvider,
    private val access: AppAccessSession,
    private val writes: WalletWriteAccess,
    private val transport: WalletTransportAccess,
    private val accounts: AccountDataSource,
) {
    internal suspend fun refreshReceipt(id: String, owner: TransactionNoteOwner, current: () -> Boolean) {
        val grant = checkNotNull(access.capture())
        val account = checkNotNull(accounts.allAccounts.value?.singleOrNull {
            it.isSelected && it.sdkAccount.accountUuid == owner.accountUuid
        })
        val selection = checkNotNull(accounts.confirmSelection(account))
        invoke(id) { current() && grant() && writes.permits(owner.token) && selection.canOperate() }
    }

    // The SDK schedules a refresh. Returning from this call does not confirm a transaction.
    suspend operator fun invoke(id: String, current: () -> Boolean) {
        require(validTransactionId(id))
        val grant = checkNotNull(access.capture())
        val token = writes.token()
        val engine = checkNotNull(synchronizers.synchronizer.value)
        transport.whileOperating {
            currentCoroutineContext().ensureActive()
            check(current() && grant() && writes.permits(token) && synchronizers.isCurrentSynchronizer(engine))
            engine.enhanceTransaction(TransactionId.new(id))
        }
    }
}

private val transactionIdPattern = Regex("[0-9a-fA-F]{64}")

internal fun validTransactionId(value: String) = transactionIdPattern.matches(value)
