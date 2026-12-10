package co.electriccoin.zcash.global

import android.content.Context
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.WalletCoordinator
import cash.z.ecc.android.sdk.model.PersistableWallet
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.provider.IsExchangeRateEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf

@OptIn(ExperimentalCoroutinesApi::class)
internal operator fun WalletCoordinator.Companion.invoke(
    context: Context,
    persistableWalletProvider: PersistableWalletProvider,
    isTorEnabledStorageProvider: IsTorEnabledStorageProvider,
    isExchangeRateEnabledStorageProvider: IsExchangeRateEnabledStorageProvider,
    resetProgressStore: ResetProgressStore,
): WalletCoordinator {
    val sdkWallet = resetProgressStore.isSdkInputSuppressed
        .flatMapLatest { suppressed -> if (suppressed) flowOf(null) else persistableWalletProvider.sdkWallet }
        .buffer(0)
    return WalletCoordinator(
        context = context,
        persistableWallet = resetProgressStore.trackWalletInput(sdkWallet),
        accountName = context.getString(R.string.accounts_zashi),
        keySource = "zashi",
        isTorEnabled = observeTorForWalletSdk(resetProgressStore.isSdkInputSuppressed) {
            isTorEnabledStorageProvider.observe()
        },
        isExchangeRateEnabled = isExchangeRateEnabledStorageProvider.observe(),
        isSyncBlocked = isSyncBlocked(context, sdkWallet, resetProgressStore),
    )
}

/**
 * [OrchardMigrationSdk.new] needs the wallet's network and endpoint, which only exist once a
 * wallet has been created — reconstructed on every [PersistableWalletProvider.persistableWallet]
 * emission (the same reactive shape [WalletCoordinator] itself uses internally to rebuild its
 * `Synchronizer`), so a fresh install with no wallet yet just reports "not blocked" instead of
 * needing an account/network that don't exist. No specific account is selected yet at this point
 * either (this runs before any [cash.z.ecc.android.sdk.Synchronizer] — and so before the account
 * picker itself — exists), so `account = null`: [OrchardMigrationSdk.isSyncBlocked] then checks
 * every account in the wallet rather than assuming one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
private fun isSyncBlocked(
    context: Context,
    sdkWallet: Flow<PersistableWallet?>,
    resetProgressStore: ResetProgressStore,
) =
    sdkWallet.flatMapLatest { wallet ->
        if (wallet == null) {
            flowOf(false)
        } else {
            resetProgressStore.observeMigrationSyncBlock {
                OrchardMigrationSdk
                    .new(
                        appContext = context,
                        zcashNetwork = wallet.network,
                        lightWalletEndpoint = wallet.endpoint,
                        account = null,
                    ).isSyncBlocked()
            }
        }
    }

/** The pending Reset must close the SDK even when the encrypted Tor setting cannot open. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun observeTorForWalletSdk(suppressed: StateFlow<Boolean>, observe: () -> Flow<Boolean?>): Flow<Boolean?> =
    flow {
        // A cold pending Reset needs an initial value to deliver null wallet input to the SDK.
        // A live Reset keeps the last setting until withdrawal, avoiding a route switch during close.
        if (suppressed.value) emit(true)
        emitAll(suppressed.flatMapLatest { if (it) emptyFlow() else observe() })
    }
