package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.model.migration.MigrationBroadcastRecovery
import co.electriccoin.zcash.ui.screen.migration.sending.MigrationSendingArgs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Allows the retained Sending screen to act on the exact foreground retry that opened it. */
class MigrationSendAuthorization {
    private val pending = AtomicReference<Request?>(null)

    fun issue(
        target: MigrationSendingArgs,
        recovery: MigrationBroadcastRecovery? = null,
        changes: Flow<Unit> = flowOf(Unit),
        permits: () -> Boolean,
    ): MigrationSendingArgs {
        val scoped = target.copy(authorizationId = UUID.randomUUID().toString())
        pending.set(Request(scoped, recovery?.id, changes, permits))
        return scoped
    }

    internal fun take(target: MigrationSendingArgs): Request? {
        val request = pending.get() ?: return null
        return request.takeIf { it.target == target && pending.compareAndSet(it, null) }
    }

    internal class Request(
        val target: MigrationSendingArgs,
        val recoveryId: String?,
        val changes: Flow<Unit>,
        val permits: () -> Boolean,
    )
}
