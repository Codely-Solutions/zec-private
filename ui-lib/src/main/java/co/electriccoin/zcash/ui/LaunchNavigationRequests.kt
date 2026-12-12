package co.electriccoin.zcash.ui

import co.electriccoin.zcash.ui.screen.error.ErrorRoute
import co.electriccoin.zcash.ui.screen.redeemgift.ScanGiftCardArgs
import co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScan
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Holds sanitized app-launch requests until the corresponding screen graph is accessible. */
@Suppress("TooManyFunctions") // One delivery queue owns launch priority and navigation acknowledgement.
class LaunchNavigationRequests {
    private val pending = MutableStateFlow(emptyList<Request>())
    private val delivery = Mutex()
    private var restoredExternalScans = false
    internal val changes = pending.asStateFlow()

    internal fun requestGiftScan() =
        offer(Kind.GIFT_SCAN, NavigationCommand.Forward(listOf(ScanGiftCardArgs(isFromExternalLink = true))))

    internal fun requestThirdPartyScan() =
        offer(Kind.THIRD_PARTY_SCAN, NavigationCommand.Forward(listOf(ThirdPartyScan)))

    internal fun updateSeedRecoveryError(route: ErrorRoute?, stillApplies: () -> Boolean) {
        pending.update { queue ->
            if (!stillApplies()) queue
            else {
                val remaining = queue.filterNot { it.kind == Kind.SEED_RECOVERY_ERROR }
                if (route == null) remaining
                else remaining + Request(
                    Kind.SEED_RECOVERY_ERROR, NavigationCommand.Forward(listOf(route)), stillApplies = stillApplies,
                )
            }
        }
    }

    internal fun saveExternalScans(): ArrayList<String> = pending.value.mapNotNullTo(ArrayList()) { request ->
        when (request.kind) {
            Kind.GIFT_SCAN, Kind.THIRD_PARTY_SCAN -> request.kind.name
            else -> null
        }
    }

    internal fun restoreExternalScans(saved: List<String>): Boolean {
        // The same process already owns the current queue, including requests it consumed after saving state.
        if (restoredExternalScans) return false
        restoredExternalScans = true
        for (kind in saved) {
            when (kind) {
                Kind.GIFT_SCAN.name -> requestGiftScan()
                Kind.THIRD_PARTY_SCAN.name -> requestThirdPartyScan()
            }
        }
        return true
    }

    fun beginMigrationProgress(ownerKey: String, retiredPlan: Boolean = false): MigrationNotice =
        MigrationNotice(ownerKey, retiredPlan).also { notice ->
            pending.update { queue ->
                queue.filterNot { it.kind == Kind.MIGRATION_PROGRESS } + Request(Kind.MIGRATION_PROGRESS, null, notice)
            }
        }

    val resolvingMigrationNotice: MigrationNotice?
        get() = pending.value.firstOrNull { it.kind == Kind.MIGRATION_PROGRESS && it.command == null }?.migrationNotice

    fun resumeMigrationLookup(interrupted: MigrationNotice): MigrationNotice? {
        val replacement = MigrationNotice(interrupted.ownerKey, interrupted.retiredPlan)
        val queue = pending.updateAndGet { requests ->
            requests.map { request ->
                if (request.migrationNotice === interrupted && request.command == null) {
                    request.copy(migrationNotice = replacement)
                } else request
            }
        }
        return replacement.takeIf { queue.any { it.migrationNotice === replacement } }
    }

    fun abandonMigrationLookup(interrupted: MigrationNotice) {
        pending.update { requests ->
            requests.filterNot { it.migrationNotice === interrupted && it.command == null }
        }
    }

    fun finishMigrationProgress(
        notice: MigrationNotice,
        command: NavigationCommand.ReplaceAll?,
        stillApplies: () -> Boolean = { true },
    ) {
        pending.update { queue ->
            queue.mapNotNull { request ->
                if (request.migrationNotice !== notice) request
                else command?.let { request.copy(command = it, stillApplies = stillApplies) }
            }
        }
    }

    internal val migrationNoticeToSave: MigrationNotice?
        get() = pending.value.firstNotNullOfOrNull { it.migrationNotice }

    internal val pendingMigrationLookup: MigrationNotice?
        get() = resolvingMigrationNotice

    fun requestMigrationRecovery(
        ownerKey: String,
        command: NavigationCommand.ReplaceAll,
        stillApplies: () -> Boolean = { true },
    ) = offer(Kind.MIGRATION_RECOVERY, command, ownerKey, stillApplies)

    fun clearMigrationRequests(ownerKey: String? = null) {
        pending.update { queue ->
            queue.filterNot { request ->
                when (request.kind) {
                    Kind.MIGRATION_PROGRESS -> ownerKey == null || request.migrationNotice?.ownerKey == ownerKey
                    Kind.MIGRATION_RECOVERY -> ownerKey == null || request.recoveryOwnerKey == ownerKey
                    else -> false
                }
            }
        }
    }

    internal suspend fun deliver(
        walletReady: Boolean,
        hasAppAccess: () -> Boolean,
        canPresentRecovery: () -> Boolean = { true },
        navigate: suspend (NavigationCommand, isCurrent: () -> Boolean) -> Boolean,
    ) = delivery.withLock {
        pending.update { requests -> requests.filter { it.stillApplies() } }
        for (request in pending.value.deliveryOrder(walletReady)) {
            if (!hasAppAccess()) return@withLock
            val command = request.command ?: continue
            if (walletReady || request.kind == Kind.THIRD_PARTY_SCAN) {
                val isCurrent = {
                    hasAppAccess() && pending.value.admits(request, walletReady, canPresentRecovery())
                }
                if (isCurrent() && navigate(command, isCurrent)) {
                    pending.update { queue -> queue.filterNot { it === request } }
                }
            }
        }
    }

    private fun offer(
        kind: Kind,
        command: NavigationCommand,
        recoveryOwnerKey: String? = null,
        stillApplies: () -> Boolean = { true },
    ) {
        pending.update { queue ->
            val request = Request(kind, command, recoveryOwnerKey = recoveryOwnerKey, stillApplies = stillApplies)
            val existing = queue.firstOrNull { it.kind == kind }
            if (kind != Kind.MIGRATION_RECOVERY && existing?.command == command) queue
            else queue.filterNot { it.kind == kind } + request
        }
    }

    class MigrationNotice internal constructor(val ownerKey: String, val retiredPlan: Boolean)

    internal data class Request(
        val kind: Kind,
        val command: NavigationCommand?,
        val migrationNotice: MigrationNotice? = null,
        val recoveryOwnerKey: String? = null,
        val stillApplies: () -> Boolean = { true },
    )

    internal enum class Kind {
        THIRD_PARTY_SCAN,
        GIFT_SCAN,
        MIGRATION_PROGRESS,
        MIGRATION_RECOVERY,
        SEED_RECOVERY_ERROR,
    }
}

private fun List<LaunchNavigationRequests.Request>.deliveryOrder(walletReady: Boolean):
    List<LaunchNavigationRequests.Request> {
    val awaitingMigration = walletReady && any {
        it.kind == LaunchNavigationRequests.Kind.MIGRATION_PROGRESS && it.command == null
    }
    // Account hydration can wait on wallet recovery. Allow its terminal error through during that wait.
    if (awaitingMigration) return filter { it.kind == LaunchNavigationRequests.Kind.SEED_RECOVERY_ERROR }
    // Migration replacement retains Home and removes its successors. Deliver it before queued scanners.
    return sortedBy { it.command !is NavigationCommand.ReplaceAll }
}

private fun List<LaunchNavigationRequests.Request>.admits(
    request: LaunchNavigationRequests.Request,
    walletReady: Boolean,
    canPresentRecovery: Boolean,
): Boolean {
    val recoveryBlocked = request.kind == LaunchNavigationRequests.Kind.MIGRATION_RECOVERY && !canPresentRecovery
    if (recoveryBlocked || !request.stillApplies()) return false
    val migrationHasPriority = walletReady && request.kind != LaunchNavigationRequests.Kind.SEED_RECOVERY_ERROR &&
        request.command !is NavigationCommand.ReplaceAll &&
        any { pending ->
            pending.kind == LaunchNavigationRequests.Kind.MIGRATION_PROGRESS ||
                (pending.kind == LaunchNavigationRequests.Kind.MIGRATION_RECOVERY &&
                    canPresentRecovery && pending.stillApplies())
        }
    return !migrationHasPriority && any { it === request }
}
