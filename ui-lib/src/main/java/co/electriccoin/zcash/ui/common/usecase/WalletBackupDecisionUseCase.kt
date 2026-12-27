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

class WalletBackupDecisionUseCase(
    private val reminders: WalletBackupReminderStore,
    private val navigation: NavigationRouter,
    private val walletWrites: WalletWriteAccess,
    private val appAccess: AppAccessSession,
    private val error: NavigateToErrorUseCase,
) {
    internal val grant = appAccess.grant
    private val saving = AtomicBoolean()
    private var acknowledged: Pair<Long, Decision>? = null

    internal enum class Decision { CONFIRM, POSTPONE, CONSENT_AND_POSTPONE }

    internal suspend operator fun invoke(
        entryId: String,
        visit: ScreenVisit?,
        grant: AppAccessSession.Grant?,
        decision: Decision,
        approved: () -> Boolean,
    ) {
        val generation = walletWrites.token()
        val permits = {
            visit?.isCurrent() == true && appAccess.permits(grant) &&
                walletWrites.permits(generation) && approved()
        }
        if (!permits() || !saving.compareAndSet(false, true)) return
        try {
            val caller = currentCoroutineContext()
            val saved = acknowledged == (generation to decision) || runCatchingRecoverable {
                walletWrites.write(generation) {
                    withContext(NonCancellable) {
                        val current = { caller.isActive && permits() }
                        val committed = when (decision) {
                            Decision.CONFIRM -> reminders.confirm(current)
                            else -> reminders.postpone(
                                decision == Decision.CONSENT_AND_POSTPONE, Instant.now(), current
                            )
                        }
                        if (committed) acknowledged = generation to decision
                        committed
                    }
                }
            }.onFailure {
                error.showFromVisit(
                    entryId, permits, ErrorArgs.General(
                        IOException("Could not save the backup decision."),
                        if (decision == Decision.CONFIRM) {
                            co.electriccoin.zcash.ui.R.string.private_backup_not_saved
                        } else {
                            co.electriccoin.zcash.ui.R.string.private_reminder_not_saved
                        }
                    )
                )
            }.getOrNull() == true
            if (saved) navigation.navigateFromVisit(entryId, permits) { NavigationCommand.BackToRoot }
        } finally {
            saving.set(false)
        }
    }
}
