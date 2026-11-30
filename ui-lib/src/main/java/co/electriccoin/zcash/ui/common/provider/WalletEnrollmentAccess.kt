package co.electriccoin.zcash.ui.common.provider

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.WalletCoordinator
import co.electriccoin.zcash.global.WalletSdkTransportGate
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@ConsistentCopyVisibility
data class WalletEnrollmentToken internal constructor(internal val wallet: Long)

class WalletEnrollmentAccess(
    private val walletWriteAccess: WalletWriteAccess,
    private val walletCoordinator: WalletCoordinator,
    private val transportAccess: WalletTransportAccess,
    private val synchronizerProvider: SynchronizerProvider,
    private val transportGate: WalletSdkTransportGate? = null,
) {
    val ownershipChanges = walletWriteAccess.admissionChanges

    fun capture(): WalletEnrollmentToken? = WalletEnrollmentToken(walletWriteAccess.token()).takeIf(::permits)

    fun permits(token: WalletEnrollmentToken): Boolean = walletWriteAccess.permits(token.wallet)

    /**
     * The user can retry while a synchronizer is restarting. Once admitted, the native mutation and
     * its receipt use the same SDK instance. Wallet reset and app endpoint changes wait for them.
     */
    suspend fun <T> complete(token: WalletEnrollmentToken, block: suspend (Synchronizer) -> T): T? {
        if (!permits(token) || transportGate?.inputSuspended == true) return null
        return transportAccess.whileOperating {
            walletWriteAccess.withSdkRecovery(token.wallet) {
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    val sdk = walletCoordinator.synchronizer.value?.takeIf {
                        !transportAccess.isRetired(it) && synchronizerProvider.isCurrentEngine(it)
                    }
                    checkNotNull(sdk) { "The wallet is connecting. Try again when it is ready." }
                    if (permits(token) && transportGate?.inputSuspended != true) block(sdk) else null
                }
            }
        }
    }

    /** Call during [complete] for writes that also use the general wallet write fence. */
    suspend fun <T> write(token: WalletEnrollmentToken, block: suspend () -> T): T? =
        walletWriteAccess.write(token.wallet) { if (permits(token)) block() else null }

    /** Publish a pending enrollment only while its original wallet and database still own it. */
    suspend fun <T> stage(token: WalletEnrollmentToken, block: () -> T): T? =
        walletWriteAccess.withSdkRecovery(token.wallet) { if (permits(token)) block() else null }
}
