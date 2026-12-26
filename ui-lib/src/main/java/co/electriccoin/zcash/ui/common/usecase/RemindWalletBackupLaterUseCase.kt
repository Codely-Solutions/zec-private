package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletBackupReminderStore
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

class RemindWalletBackupLaterUseCase(
    private val reminders: WalletBackupReminderStore,
    private val navigation: NavigationRouter,
    private val walletWrites: WalletWriteAccess,
    private val appAccess: AppAccessSession,
    private val error: NavigateToErrorUseCase,
) {
    internal val grant = appAccess.grant
    private val saving = AtomicBoolean()
    private var acknowledgedGeneration: Long? = null

    internal suspend operator fun invoke(
        entryId: String,
        visit: ScreenVisit?,
        grant: AppAccessSession.Grant?,
        persistConsent: Boolean,
        canPostpone: () -> Boolean,
    ) {
        val generation = walletWrites.token()
        val permits = {
            visit?.isCurrent() == true && appAccess.permits(grant) &&
                walletWrites.permits(generation) && canPostpone()
        }
        if (!permits() || !saving.compareAndSet(false, true)) return
        try {
            val caller = currentCoroutineContext()
            val saved = acknowledgedGeneration == generation || runCatchingRecoverable {
                walletWrites.write(generation) {
                    withContext(NonCancellable) {
                        val committed = reminders.postpone(persistConsent, Instant.now()) {
                            caller.isActive && permits()
                        }
                        if (committed) acknowledgedGeneration = generation
                        committed
                    }
                }
            }.onFailure {
                error.showFromVisit(
                    entryId, permits, ErrorArgs.General(
                        IOException("Could not save the backup reminder."),
                        co.electriccoin.zcash.ui.R.string.private_reminder_not_saved
                    )
                )
            }.getOrNull() == true
            if (saved) navigation.navigateFromVisit(entryId, permits) { NavigationCommand.BackToRoot }
        } finally {
            saving.set(false)
        }
    }
}
