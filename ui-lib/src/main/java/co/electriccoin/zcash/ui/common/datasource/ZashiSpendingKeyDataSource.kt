package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.bip39.Mnemonics
import cash.z.ecc.android.bip39.toSeed
import cash.z.ecc.android.sdk.Broadcaster
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.CreatedTransaction
import cash.z.ecc.android.sdk.model.FirstClassByteArray
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.UnifiedSpendingKey
import cash.z.ecc.android.sdk.tool.DerivationTool
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface ZashiSpendingKeyDataSource {
    suspend fun paymentSigner(): PaymentSigner

    suspend fun getZashiSpendingKey(): UnifiedSpendingKey
}

class ZashiSpendingKeyDataSourceImpl(
    private val persistableWalletProvider: PersistableWalletProvider,
    private val accountDataSource: AccountDataSource,
    private val walletWrites: WalletWriteAccess,
) : ZashiSpendingKeyDataSource {
    override suspend fun paymentSigner(): PaymentSigner {
        val generation = walletWrites.token()
        val account = accountDataSource.getZashiAccount().sdkAccount
        check(walletWrites.permits(generation))
        return PaymentSigner(account, { walletWrites.permits(generation) }) {
            val wallet = persistableWalletProvider.requirePersistableWallet()
            check(accountDataSource.getZashiAccount().sdkAccount.accountUuid == account.accountUuid)
            Mnemonics.MnemonicCode(wallet.seedPhrase.joinToString()).toSeed()
        }
    }

    override suspend fun getZashiSpendingKey(): UnifiedSpendingKey =
        withContext(Dispatchers.IO) {
            val persistableWallet = persistableWalletProvider.requirePersistableWallet()

            val bip39Seed = Mnemonics.MnemonicCode(persistableWallet.seedPhrase.joinToString()).toSeed()
            DerivationTool.getInstance().deriveUnifiedSpendingKey(
                seed = bip39Seed,
                network = persistableWallet.network,
                accountIndex = accountDataSource.getZashiAccount().hdAccountIndex,
            )
        }
}

// The SDK's byte wrapper renders its contents. Never store it in a payment or state object.
class PaymentSigner internal constructor(
    private val account: Account,
    private val current: () -> Boolean,
    private val derive: suspend () -> ByteArray,
) {
    internal suspend fun create(
        broadcaster: Broadcaster,
        proposal: Proposal,
        submitDeadline: kotlin.time.Instant? = null,
        admit: () -> Unit,
    ): List<CreatedTransaction> {
        check(current())
        val bytes = derive()
        try {
            check(current())
            admit()
            return broadcaster.createProposedTransactions(
                proposal, account, FirstClassByteArray(bytes), submitDeadline = submitDeadline,
            )
        } finally {
            bytes.fill(0)
        }
    }
}
