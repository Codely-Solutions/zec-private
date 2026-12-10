package co.electriccoin.zcash.ui.screen.deletewallet

import android.content.Context
import cash.z.ecc.android.sdk.WalletCoordinator
import cash.z.ecc.android.sdk.model.ZcashNetwork
import cash.z.ecc.sdk.type.fromResources
import co.electriccoin.zcash.ui.common.provider.DirectorySync
import co.electriccoin.zcash.ui.common.provider.SdkEncryptedPreferenceRecoveryProvider
import co.electriccoin.zcash.ui.common.provider.eraseInactiveSdkData
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/** Called under Reset Zashi's single admitted, durably pending reset. */
class ResetWalletSdkDataUseCase(
    private val context: Context,
    private val coordinator: WalletCoordinator,
    private val preferenceRecovery: SdkEncryptedPreferenceRecoveryProvider,
    private val progressStore: ResetProgressStore,
    private val directorySync: DirectorySync,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend operator fun invoke() {
        val network = ZcashNetwork.fromResources(context)
        val ready = withTimeoutOrNull(5.seconds) {
            combine(
                coordinator.synchronizer,
                coordinator.isSeedMismatch,
                progressStore.isSdkInputWithdrawn,
            ) { synchronizer, seedMismatch, inputWithdrawn ->
                synchronizer == null && !seedMismatch && inputWithdrawn
            }.first { it }
            true
        }
        check(ready == true) { "Still waiting for the wallet SDK to close" }
        // Wallet input delivery can precede native teardown. The public erasers enforce native ownership.
        val erased = withTimeoutOrNull(30.seconds) {
            withContext(ioDispatcher) {
                progressStore.withMigrationInputStopped {
                    preferenceRecovery.ensureReadable()
                    eraseInactiveSdkData(context, network, directorySync)
                }
            }
            true
        }
        check(erased == true) { "Could not confirm SDK wallet data erasure" }
    }

    /** A cold app preference reopen can repair their shared key while Reset is still pending. */
    internal suspend fun confirmSdkPreferencesAfterClear() {
        val confirmed = withTimeoutOrNull(5.seconds) {
            progressStore.withMigrationInputStopped { preferenceRecovery.ensureReadable() }
            true
        }
        check(confirmed == true) { "Could not confirm access to wallet SDK preferences after Reset" }
    }
}
