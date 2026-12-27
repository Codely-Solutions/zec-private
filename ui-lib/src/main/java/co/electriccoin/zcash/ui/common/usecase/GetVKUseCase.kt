package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.model.VKType
import co.electriccoin.zcash.ui.common.model.viewingKey
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map

class GetVKUseCase(
    private val accounts: AccountDataSource
) {
    fun observe(type: VKType): Flow<String?> =
        accounts.selectedAccount
            .dropWhile { it == null }
            .map { it?.sdkAccount?.viewingKey(type) }
            .distinctUntilChanged()

    internal val selectionChecks get() = accounts.selectionChecks

    internal suspend fun confirm(type: VKType, key: String): ConfirmedAccountSelection? {
        val revision = accounts.selectionRevision
        val owner = accounts.allAccounts.value?.singleOrNull { it.isSelected }
        if (owner == null || owner.sdkAccount.viewingKey(type) != key) return null
        return runCatchingRecoverable { accounts.confirmSelection(owner) }
            .getOrNull()?.takeIf { revision == accounts.selectionRevision }
    }

    fun observeAvailability(): Flow<Map<VKType, Boolean>> =
        accounts.selectedAccount.filterNotNull().map { account ->
            VKType.entries.associateWith { type -> account.sdkAccount.viewingKey(type) != null }
        }
}
