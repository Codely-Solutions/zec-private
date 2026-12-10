package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import cash.z.ecc.android.sdk.model.BlockHeight
import cash.z.ecc.android.sdk.model.SeedPhrase
import cash.z.ecc.android.sdk.model.ZcashNetwork
import cash.z.ecc.sdk.type.fromResources
import co.electriccoin.zcash.ui.common.repository.WalletRepository

class RestoreWalletUseCase(
    private val walletRepository: WalletRepository,
    private val context: Context,
) {
    fun abandonUnwrittenRestore(seed: SeedPhrase, birthday: BlockHeight, enableTor: Boolean) {
        walletRepository.abandonUnwrittenRestore(ZcashNetwork.fromResources(context), seed, birthday, enableTor)
    }

    suspend operator fun invoke(
        seedPhrase: SeedPhrase,
        enableTor: Boolean,
        birthday: BlockHeight,
        canStart: () -> Boolean = { true },
    ) {
        walletRepository.restoreWallet(
            network = ZcashNetwork.fromResources(context),
            seedPhrase = seedPhrase,
            birthday = birthday,
            enableTor = enableTor,
            canStart = canStart,
        ).await()
    }
}
