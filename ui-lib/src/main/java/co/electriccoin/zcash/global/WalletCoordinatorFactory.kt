package co.electriccoin.zcash.global

import android.content.Context
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.WalletCoordinator
import cash.z.ecc.android.sdk.model.PersistableWallet
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.provider.IsExchangeRateEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.sameSdkWalletInput
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.flowOf

internal operator fun WalletCoordinator.Companion.invoke(
    context: Context,
    persistableWalletProvider: PersistableWalletProvider,
    isTorEnabledStorageProvider: IsTorEnabledStorageProvider,
    isExchangeRateEnabledStorageProvider: IsExchangeRateEnabledStorageProvider,
    resetProgressStore: ResetProgressStore,
    transportGate: WalletSdkTransportGate,
): WalletCoordinator {
    val generation = persistableWalletProvider.readGeneration
    val suppressed = resetProgressStore.isSdkInputSuppressed
    val decisions = transportGate.walletDecisions(persistableWalletProvider.sdkWalletReads, generation, suppressed)
    return WalletCoordinator(
        context = context,
        persistableWallet = resetProgressStore.trackWalletInput(
            transportGate.walletInput(decisions, generation, suppressed),
        ),
        accountName = context.getString(R.string.accounts_zashi),
        keySource = "zashi",
        isTorEnabled = transportGate.transportInput(isTorEnabledStorageProvider::observe, generation, suppressed),
        isExchangeRateEnabled = isExchangeRateEnabledStorageProvider.observe(),
        isSyncBlocked = observeWalletMigrationSyncBlock(
            decisions.map { it.wallet }.distinctUntilChanged(::sameSdkWalletInput),
            resetProgressStore,
        ) { wallet ->
            OrchardMigrationSdk.new(
                appContext = context,
                zcashNetwork = wallet.network,
                lightWalletEndpoint = wallet.endpoint,
                account = null,
            ).isSyncBlocked()
        },
    )
}

/**
 * Keep ordinary sync paused until the migration state for the admitted wallet is known.
 * A transport withdrawal can mean the same wallet is about to resume with its migration pause intact.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun observeWalletMigrationSyncBlock(
    sdkWallet: Flow<PersistableWallet?>,
    resetProgressStore: ResetProgressStore,
    observe: (PersistableWallet) -> Flow<Boolean>,
): Flow<Boolean> = sdkWallet.flatMapLatest { wallet ->
    if (wallet == null) {
        flowOf(true)
    } else {
        resetProgressStore.observeMigrationSyncBlock { observe(wallet) }.onStart { emit(true) }
    }
}.distinctUntilChanged()
