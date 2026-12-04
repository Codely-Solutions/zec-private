package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Finds the view-only account a route names by its storage-key id. Any other kind of account with
 * that id counts as missing, so the edit and remove screens can never act on the Zodl account or a
 * hardware wallet.
 */
internal class GetViewOnlyAccountUseCase(
    private val getWalletAccounts: GetWalletAccountsUseCase,
) {
    /** Use only an already loaded account when starting a removal. */
    fun current(accountKeyId: String): ViewOnlyAccount? =
        getWalletAccounts.observe().value?.findViewOnly(accountKeyId)

    /** Null means the account list is unavailable. False means the loaded list lacks this account. */
    fun observePresence(accountKeyId: String): Flow<Boolean?> =
        getWalletAccounts.observe().map { accounts -> accounts?.let { it.findViewOnly(accountKeyId) != null } }

    private fun List<WalletAccount>.findViewOnly(accountKeyId: String): ViewOnlyAccount? =
        firstOrNull { it.sdkAccount.accountUuid.toStorageKeyId() == accountKeyId } as? ViewOnlyAccount
}
