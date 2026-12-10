package co.electriccoin.zcash.ui.screen.migration.progress

import cash.z.ecc.android.sdk.MigrationNextAction
import cash.z.ecc.android.sdk.MigrationTransferState
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.MutableLce
import co.electriccoin.zcash.ui.common.model.guardLoading
import co.electriccoin.zcash.ui.common.provider.IsMigrationTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.RetryMigrationTorUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import co.electriccoin.zcash.ui.design.R as DesignR

/** Keeps an explicit retry with the wallet and progress visit that offered it. */
class MigrationTorRecovery(
    pendingTor: PendingMigrationTorFailureStorageProvider,
    tor: IsMigrationTorEnabledStorageProvider,
    private val migrationWrites: MigrationWalletWrites,
    private val appAccess: AppAccessSession,
    private val retryTor: RetryMigrationTorUseCase,
) {
    private val visit = MutableStateFlow<Any?>(null)
    internal val foreground = visit.asStateFlow()
    internal val pending = combine(pendingTor.observe(), tor.observe()) { marked, enabled -> marked && enabled }

    internal fun onResumed(resumed: Boolean) {
        visit.value = if (resumed) Any() else null
    }

    internal fun action(
        accountKey: String,
        rows: List<MigrationTransferState>,
        torFailed: Boolean,
        displayedVisit: Any?,
        retryState: MutableLce<Unit>,
    ): ButtonState? {
        if (!torFailed || displayedVisit == null) return null
        val displayed = rows.firstOrNull { it.action == MigrationNextAction.BROADCAST && it.isProved && !it.isSent }
        val owner = migrationWrites.captureSelected()?.takeIf { it.accountKey == accountKey }
        val grant = appAccess.capture()
        return if (displayed == null || owner == null || grant == null) {
            null
        } else {
            ButtonState(text = stringRes(DesignR.string.migrationProgress_retryOverTor), onClick = {
                val stillOwnsVisit = {
                    grant() && visit.value === displayedVisit && migrationWrites.currentAccount(owner) != null
                }
                retryState.guardLoading {
                    if (stillOwnsVisit()) retryState.execute { retryTor.invoke(owner, displayed, stillOwnsVisit) }
                }
            })
        }
    }
}
