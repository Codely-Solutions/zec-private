package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.captureWalletScreenAction
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.walletScreenActionChanges
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletBackupReminderStore
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.error.showFrom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

class RemindWalletBackupLaterUseCase(
    private val navigationRouter: NavigationRouter,
    private val reminders: WalletBackupReminderStore,
    private val walletWrites: WalletWriteAccess,
    private val appAccess: AppAccessSession,
    private val error: NavigateToErrorUseCase,
) {
    private val saving = AtomicBoolean()
    private var acknowledgedGeneration: Long? = null

    internal fun actionChanges(sourceEntryId: String) = merge(
        navigationRouter.walletScreenActionChanges(sourceEntryId, appAccess), walletWrites.admissionChanges,
    )

    internal fun capture(sourceEntryId: String?, ownsAction: () -> Boolean = { true }): (() -> Boolean)? {
        val ownsVisit = navigationRouter.captureWalletScreenAction(sourceEntryId, appAccess) ?: return null
        val generation = walletWrites.token()
        return { ownsVisit() && walletWrites.permits(generation) && ownsAction() }
    }

    @Suppress("TooGenericExceptionCaught") // Send only a generic error to the original backup screen.
    suspend operator fun invoke(persistConsent: Boolean, sourceEntryId: String?, permits: () -> Boolean) {
        if (!permits() || !saving.compareAndSet(false, true)) return
        try {
            val generation = walletWrites.token()
            val written = acknowledgedGeneration == generation || writeReminder(persistConsent, generation, permits)
            if (written) navigationRouter.stageResultFrom(sourceEntryId, permits) { NavigationCommand.BackToRoot }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error.showFrom(
                sourceEntryId,
                ErrorArgs.General(IOException("Could not save the backup reminder.")),
                isStillAllowed = permits,
            )
        } finally {
            saving.set(false)
        }
    }

    private suspend fun writeReminder(
        persistConsent: Boolean,
        generation: Long,
        permits: () -> Boolean,
    ): Boolean {
        val caller = currentCoroutineContext()
        return walletWrites.write(generation) {
            withContext(NonCancellable) {
                val committed = reminders.postpone(persistConsent, Instant.now()) {
                    caller.isActive && walletWrites.permits(generation) && permits()
                }
                if (committed) acknowledgedGeneration = generation
                committed
            }
        } == true
    }
}
