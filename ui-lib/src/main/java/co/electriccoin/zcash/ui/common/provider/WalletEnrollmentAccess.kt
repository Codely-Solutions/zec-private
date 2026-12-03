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
        if (!canAdmit(token)) return null
        return transportAccess.whileOperating { completeOnCurrentEngine(token, { true }, block) }
    }

    /** Imports that can rebuild the SDK need an exclusive turn before any SDK or wallet write. */
    suspend fun <T> completeForRebuild(
        token: WalletEnrollmentToken,
        permitsEntry: () -> Boolean = { true },
        block: suspend (Synchronizer) -> T,
    ): T? {
        if (!canAdmit(token) || !permitsEntry()) return null
        val admitted = transportAccess.ifIdleSwitch {
            Result.success(completeOnCurrentEngine(token, permitsEntry, block))
        }
        if (admitted == null && canAdmit(token) && permitsEntry()) throw WalletEnrollmentBusyException()
        return admitted?.getOrThrow()
    }

    private fun canAdmit(token: WalletEnrollmentToken) =
        permits(token) && transportGate?.inputSuspended != true

    private suspend fun <T> completeOnCurrentEngine(
        token: WalletEnrollmentToken,
        permitsEntry: () -> Boolean,
        block: suspend (Synchronizer) -> T,
    ): T? = walletWriteAccess.withSdkRecovery(token.wallet) {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        if (!canAdmit(token) || !permitsEntry()) return@withSdkRecovery null
        withContext(NonCancellable) {
            val sdk = walletCoordinator.synchronizer.value?.takeIf {
                !transportAccess.isRetired(it) && synchronizerProvider.isCurrentEngine(it)
            }
            checkNotNull(sdk) { "The wallet is connecting. Try again when it is ready." }
            caller.ensureActive()
            if (canAdmit(token) && permitsEntry()) block(sdk) else null
        }
    }

    /** Call during enrollment for writes that also use the general wallet write fence. */
    suspend fun <T> write(token: WalletEnrollmentToken, block: suspend () -> T): T? =
        walletWriteAccess.write(token.wallet) { if (permits(token)) block() else null }

    /** Publish a pending enrollment only while its original wallet and database still own it. */
    suspend fun <T> stage(token: WalletEnrollmentToken, block: () -> T): T? =
        walletWriteAccess.withSdkRecovery(token.wallet) { if (permits(token)) block() else null }
}

internal class WalletEnrollmentBusyException : IllegalStateException("A wallet operation is still running")
