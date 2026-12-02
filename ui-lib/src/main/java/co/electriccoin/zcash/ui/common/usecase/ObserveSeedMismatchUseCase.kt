package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.LaunchNavigationRequests
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive

/**
 * Observes the SDK for mismatch episodes independently of the UI lifecycle. A repeated mismatch after
 * the stored wallet was reread offers help for the initiating wallet.
 */
class ObserveSeedMismatchUseCase(
    private val synchronizerProvider: SynchronizerProvider,
    private val recoverFromSeedMismatch: RecoverFromSeedMismatchUseCase,
    private val navigateToError: NavigateToErrorUseCase,
    private val launchNavigation: LaunchNavigationRequests,
    private val walletWriteAccess: WalletWriteAccess,
) {
    suspend operator fun invoke() {
        val mismatch = synchronizerProvider.isSeedMismatch
        while (currentCoroutineContext().isActive) {
            mismatch.first { it }
            val reopened = runRecovery(walletWriteAccess.token())
            // A successful read retry already witnessed the clear. Collect afresh so a new true
            // is visible even when the SDK's StateFlow conflates the intervening false.
            if (!reopened) mismatch.first { !it }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun runRecovery(token: Long): Boolean {
        val stillApplies = { walletWriteAccess.permits(token) }
        if (!stillApplies()) return false
        return try {
            recoverFromSeedMismatch(token).also {
                launchNavigation.updateSeedRecoveryError(null, stillApplies)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Twig.error { "Seed-mismatch recovery failed (${e.javaClass.simpleName})" }
            if (stillApplies()) {
                val failure = navigateToError.stage(ErrorArgs.SeedRecoveryFailed(stillApplies))
                launchNavigation.updateSeedRecoveryError(failure, stillApplies)
            }
            false
        }
    }
}
