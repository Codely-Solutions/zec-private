package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.MigrationState
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.WalletActionAccess
import co.electriccoin.zcash.work.MigrationAccountRetirement

/** Admit a new plan for the selected account after the SDK retired its previous plan. */
class MigrationReplanAccess(
    private val selectedAccount: GetSelectedWalletAccountUseCase,
    private val walletActionAccess: WalletActionAccess,
    private val getMigrationSdk: GetOrchardMigrationSdkUseCase,
) {
    suspend fun capture(owner: String): (() -> Boolean)? {
        val account = selectedAccount.current()?.takeIf {
            (it is ZodlAccount || it is KeystoneAccount) && it.isSpendable &&
                it.sdkAccount.accountUuid.toStorageKeyId() == owner
        }
        val access = account?.let { walletActionAccess.capture(it) } ?: return null
        val current = { access() && !MigrationAccountRetirement.blocks(owner) }
        val state = getMigrationSdk.fromHydratedAccounts(owner)?.getMigrationStateUnreconciled()
        return current.takeIf { state is MigrationState.ReadyToPropose && it() }
    }
}
