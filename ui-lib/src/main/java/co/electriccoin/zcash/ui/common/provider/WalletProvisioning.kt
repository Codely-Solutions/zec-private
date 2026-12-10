package co.electriccoin.zcash.ui.common.provider

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.WalletInitMode
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.PersistableWallet
import cash.z.ecc.android.sdk.tool.DerivationTool

/** Retire the pending SDK mode only after that seed has its first native account. */
class WalletProvisioning(private val wallets: PersistableWalletProviderImpl) {
    internal suspend fun confirm(
        engine: Synchronizer,
        accounts: List<Account>,
        keySource: String?,
        isCurrentEngine: () -> Boolean,
    ) {
        if (!isCurrentEngine() || keySource == null) return
        val primary = accounts.firstOrNull { it.keySource == keySource && it.hdAccountIndex?.index == 0L }
        val storedKey = primary?.ufvk ?: return
        val generation = wallets.writeVersion
        val wallet = wallets.getPersistableWallet()?.takeIf {
            it.walletInitMode != WalletInitMode.ExistingWallet && it.network == engine.network
        }
        if (wallet != null && storedKey == deriveFirstFullViewingKey(wallet)) {
            wallets.markProvisioned(wallet, generation, isCurrentEngine)
        }
    }
}

private suspend fun deriveFirstFullViewingKey(wallet: PersistableWallet): String {
    val seed = wallet.seedPhrase.toByteArray()
    return try {
        DerivationTool.getInstance().deriveUnifiedFullViewingKeys(seed, wallet.network, 1).single().encoding
    } finally {
        seed.fill(0)
    }
}
