package co.electriccoin.zcash.migration

import android.content.Context
import android.content.Intent
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import cash.z.ecc.android.sdk.InternalTestingApi
import co.electriccoin.zcash.ui.MainActivity
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.migration.MigrationAppHooks
import co.electriccoin.zcash.ui.common.migration.MigrationDebugActions
import co.electriccoin.zcash.ui.common.migration.MigrationGate
import co.electriccoin.zcash.ui.common.migration.MigrationNavContributor
import co.electriccoin.zcash.ui.common.migration.MigrationNavigator
import co.electriccoin.zcash.ui.common.migration.MigrationSyncedHook
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.model.canRetireLegacyReminder
import co.electriccoin.zcash.ui.common.provider.MigrationGateBypassStorageProvider
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPcztsRepository
import co.electriccoin.zcash.ui.common.repository.PendingMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.usecase.CheckMigrationRecoveryUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.OnMigrationSyncCompletedUseCase
import co.electriccoin.zcash.ui.common.usecase.RestartMigrationUseCase
import co.electriccoin.zcash.ui.dialogComposable
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import co.electriccoin.zcash.ui.screen.migration.battery.MigrationBatteryArgs
import co.electriccoin.zcash.ui.screen.migration.battery.MigrationBatteryScreen
import co.electriccoin.zcash.ui.screen.migration.complete.MigrationCompleteArgs
import co.electriccoin.zcash.ui.screen.migration.complete.MigrationCompleteScreen
import co.electriccoin.zcash.ui.screen.migration.customservertor.MigrationCustomServerTorArgs
import co.electriccoin.zcash.ui.screen.migration.customservertor.MigrationCustomServerTorScreen
import co.electriccoin.zcash.ui.screen.migration.howitworks.MigrationHowItWorksArgs
import co.electriccoin.zcash.ui.screen.migration.howitworks.MigrationHowItWorksScreen
import co.electriccoin.zcash.ui.screen.migration.invalid.MigrationTransferInvalidArgs
import co.electriccoin.zcash.ui.screen.migration.invalid.MigrationTransferInvalidScreen
import co.electriccoin.zcash.ui.screen.migration.keystonescan.MigrationKeystoneScanArgs
import co.electriccoin.zcash.ui.screen.migration.keystonescan.MigrationKeystoneScanScreen
import co.electriccoin.zcash.ui.screen.migration.keystonesign.MigrationKeystoneSignArgs
import co.electriccoin.zcash.ui.screen.migration.keystonesign.MigrationKeystoneSignScreen
import co.electriccoin.zcash.ui.screen.migration.lockexplainer.MigrationLockExplainerArgs
import co.electriccoin.zcash.ui.screen.migration.lockexplainer.MigrationLockExplainerScreen
import co.electriccoin.zcash.ui.screen.migration.notification.MigrationNotificationArgs
import co.electriccoin.zcash.ui.screen.migration.notification.MigrationNotificationScreen
import co.electriccoin.zcash.ui.screen.migration.privacy.MigrationPrivacyArgs
import co.electriccoin.zcash.ui.screen.migration.privacy.MigrationPrivacyScreen
import co.electriccoin.zcash.ui.screen.migration.progress.MigrationAccountProgressArgs
import co.electriccoin.zcash.ui.screen.migration.progress.MigrationProgressArgs
import co.electriccoin.zcash.ui.screen.migration.progress.MigrationProgressScreen
import co.electriccoin.zcash.ui.screen.migration.restart.MigrationRestartArgs
import co.electriccoin.zcash.ui.screen.migration.restart.MigrationRestartScreen
import co.electriccoin.zcash.ui.screen.migration.review.MigrationReviewArgs
import co.electriccoin.zcash.ui.screen.migration.review.MigrationReviewScreen
import co.electriccoin.zcash.ui.screen.migration.scheduled.MigrationScheduledArgs
import co.electriccoin.zcash.ui.screen.migration.scheduled.MigrationScheduledScreen
import co.electriccoin.zcash.ui.screen.migration.sending.MigrationSendingArgs
import co.electriccoin.zcash.ui.screen.migration.setup.MigrationSetupArgs
import co.electriccoin.zcash.ui.screen.migration.setup.MigrationSetupScreen
import co.electriccoin.zcash.ui.screen.migration.success.MigrationSuccessArgs
import co.electriccoin.zcash.ui.screen.migration.success.MigrationSuccessScreen
import co.electriccoin.zcash.ui.screen.migration.torfailure.MigrationTorFailureArgs
import co.electriccoin.zcash.ui.screen.migration.torfailure.MigrationTorFailureScreen
import co.electriccoin.zcash.work.MigrationScheduler
import co.electriccoin.zcash.work.MigrationDueAlarmScheduler
import co.electriccoin.zcash.work.MigrationDriveOnce
import co.electriccoin.zcash.work.MigrationLiveDriver
import co.electriccoin.zcash.work.MigrationWorkerHeartbeat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class MigrationGateImpl(
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    private val gateBypassStorage: MigrationGateBypassStorageProvider,
    private val accounts: AccountDataSource,
    private val drive: MigrationDriveOnce,
) : MigrationGate {
    override suspend fun runDailySyncIfIdle(sync: suspend () -> Unit) {
        drive.runDailySync {
            if (!isMigrationActive()) sync()
        }
    }

    // Sync covers the wallet. Only the restart action below follows the selected account.
    // If startup or a database read stalls, skip this daily run rather than racing a migration.
    @Suppress("TooGenericExceptionCaught")
    internal suspend fun isMigrationActive(): Boolean =
        try {
            withTimeoutOrNull(ACCOUNT_CHECK_TIMEOUT) {
                val members = accounts.membership.filterNotNull().first()
                members.ids.isEmpty() || members.spendableIds.any { id ->
                    val sdk = getOrchardMigrationSdk.forRegisteredOwner(id.toStorageKeyId()) ?: return@any true
                    sdk.getMigrationStateUnreconciled() is cash.z.ecc.android.sdk.MigrationState.InProgress ||
                        sdk.isSyncBlocked().first()
                } || accounts.membership.value != members
            } ?: true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            migrationLog("Background sync deferred because migration status is unavailable.")
            true
        }

    private companion object {
        val ACCOUNT_CHECK_TIMEOUT = 30.seconds
    }

    /** Persisted: GetOrchardMigrationSdkUseCase applies the stored value to every SDK instance it builds. */
    override suspend fun isNetworkUpgradeGateBypassEnabled(): Boolean = gateBypassStorage.isEnabled()

    @OptIn(InternalTestingApi::class)
    override suspend fun setNetworkUpgradeGateBypass(enabled: Boolean) {
        gateBypassStorage.setEnabled(enabled)
        runCatching { getOrchardMigrationSdk().setMigrationNetworkUpgradeGateBypass(enabled) }
    }

    override suspend fun isRestartAvailable(): Boolean =
        runCatching {
            when (getOrchardMigrationSdk().getMigrationStateUnreconciled()) {
                is cash.z.ecc.android.sdk.MigrationState.InProgress,
                is cash.z.ecc.android.sdk.MigrationState.RequiresAttention -> true

                else -> false
            }
        }.getOrDefault(false)
}

class MigrationSyncedHookImpl(
    private val onMigrationSyncCompleted: OnMigrationSyncCompletedUseCase,
    private val accountDataSource: AccountDataSource,
) : MigrationSyncedHook {
    override suspend fun onSynced(isCurrentEngine: () -> Boolean) {
        val members = accountDataSource.membership.value
        val keys = members?.spendableIds.orEmpty().map { it.toStorageKeyId() }
        if (isCurrentEngine() && (members?.ids.isNullOrEmpty() || keys.isNotEmpty())) {
            onMigrationSyncCompleted(keys, isCurrentEngine)
        }
    }
}

class MigrationAppHooksImpl(
    private val checkMigrationRecovery: CheckMigrationRecoveryUseCase,
    private val accountDataSource: AccountDataSource,
    private val migrationNotifier: MigrationNotifier,
    private val context: Context,
    private val migrationLiveDriver: MigrationLiveDriver,
    private val migrationDriveOnce: MigrationDriveOnce,
    private val resetProgress: ResetProgressStore,
    private val walletWriteAccess: WalletWriteAccess,
    private val pendingSchedule: PendingMigrationScheduleRepository,
    private val pendingSignatures: PendingKeystoneMigrationPcztsRepository,
) : MigrationAppHooks {
    private val pendingNotification = MutableStateFlow<MigrationNotification?>(null)
    private val notificationDelivery = Mutex()
    override val notificationChanges = combine(
        pendingNotification,
        accountDataSource.allAccounts,
        accountDataSource.membership,
        accountDataSource.selectionChecks,
    ) { _, _, _, _ -> Unit }

    override fun handleIntent(
        intent: Intent,
        scope: CoroutineScope,
        isRedelivery: Boolean,
    ): Boolean =
        when {
            isRedelivery || !addressedToMainActivity(intent) -> false
            intent.getBooleanExtra(MigrationNotifier.EXTRA_RUN_STEP, false) -> enqueueNotification(intent, scope)
            intent.getBooleanExtra(MigrationNotifier.EXTRA_OPEN_MIGRATION, false) -> enqueueNotification(intent)
            else -> false
        }

    private fun addressedToMainActivity(intent: Intent): Boolean = intent.component?.let {
        it.packageName == context.packageName && it.className == MainActivity::class.java.name
    } == true

    private fun enqueueNotification(intent: Intent, workerScope: CoroutineScope? = null): Boolean {
        val key = intent.getStringExtra(MigrationNotifier.EXTRA_ACCOUNT_KEY_ID)
            ?.takeIf { ACCOUNT_KEY.matches(it) && !resetProgress.isPending.value } ?: return false
        val request = MigrationNotification(key, walletWriteAccess.token(), accountDataSource.selectionRevision)
        pendingNotification.value = request
        // A reminder can outlive its scheduled transfer. Run the same recovery as onStart
        // for warm launches too. Only the authenticated presentation path may switch accounts.
        workerScope?.launch { repairScheduledWork() }
        return true
    }

    @Suppress("TooGenericExceptionCaught") // A storage or navigation failure must leave the wallet usable.
    override suspend fun presentNotification(
        canPresent: () -> Boolean,
        navigate: suspend (NavigationCommand.ReplaceAll, () -> Boolean) -> Boolean,
    ): Unit = notificationDelivery.withLock {
        val request = pendingNotification.value ?: return@withLock
        val target = notificationTarget(request) ?: return@withLock
        val stillPresent = {
            canPresent() && stillPending(request)
        }
        if (!stillPresent()) return@withLock
        try {
            if (target.isSelected) {
                val confirmed = accountDataSource.confirmSelection(target) ?: return@withLock
                val canOpen = { stillPresent() && confirmed.canOperate() }
                val progress = MigrationAccountProgressArgs(request.accountKey)
                val command = NavigationCommand.ReplaceAll(listOf(progress))
                if (navigate(command, canOpen)) {
                    pendingNotification.compareAndSet(request, null)
                }
            } else {
                request.selectOnce(accountDataSource, target) { stillPending(request) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            pendingNotification.compareAndSet(request, null)
            migrationLog("Migration notification could not open progress (${e.javaClass.simpleName}).")
        }
    }

    private fun notificationTarget(request: MigrationNotification): WalletAccount? {
        val members = accountDataSource.membership.value ?: return null
        return if (!stillPending(request) || members.ids.none { it.toStorageKeyId() == request.accountKey }) {
            pendingNotification.compareAndSet(request, null)
            null
        } else {
            // Keep the request queued until the corresponding receiver is ready.
            accountDataSource.allAccounts.value?.firstOrNull {
                it.sdkAccount.accountUuid.toStorageKeyId() == request.accountKey
            }
        }
    }

    private fun stillPending(request: MigrationNotification): Boolean =
        pendingNotification.value === request && request.walletGeneration == walletWriteAccess.token() &&
            !resetProgress.isPending.value && !request.superseded(accountDataSource.selectionRevision)

    override suspend fun checkRecovery(
        canPresent: () -> Boolean,
        navigate: suspend (NavigationCommand.ReplaceAll, () -> Boolean) -> Boolean,
    ) {
        val generation = walletWriteAccess.token()
        val stillOwnsWallet = {
            canPresent() && generation == walletWriteAccess.token() &&
                !resetProgress.isPending.value && pendingNotification.value == null
        }
        checkMigrationRecovery(stillOwnsWallet) { owner ->
            val canOpen = {
                stillOwnsWallet() && accountDataSource.allAccounts.value.orEmpty().any {
                    it.isSelected && it.sdkAccount.accountUuid.toStorageKeyId() == owner
                }
            }
            val command = NavigationCommand.ReplaceAll(listOf(MigrationAccountProgressArgs(owner)))
            canOpen() && navigate(command, canOpen)
        }
    }

    override suspend fun repairScheduledWork() = coroutineScope {
        if (resetProgress.isPending.value) return@coroutineScope
        val repair = launch { checkMigrationRecovery.repairScheduledWork() }
        val reset = launch {
            resetProgress.isPending.first { it }
            repair.cancel()
        }
        try {
            repair.join()
        } finally {
            reset.cancel()
        }
    }

    override suspend fun removeAccount(accountKeyId: String, delete: suspend () -> Unit) {
        val generation = walletWriteAccess.token()
        val removed = migrationDriveOnce.withExclusiveAccess {
            val known = accountDataSource.membership.value?.ids.orEmpty().map { it.toStorageKeyId() }
            check(accountKeyId in known && accountDataSource.allAccounts.value.orEmpty().any {
                it.sdkAccount.accountUuid.toStorageKeyId() == accountKeyId
            }) { "Account unavailable" }
            walletWriteAccess.commitAccountRemoval(generation, delete) {
                migrationLiveDriver.stop(accountKeyId)
                cancelMigrationWork(accountKeyId)
                if (canRetireLegacyReminder(accountKeyId, known, MigrationWorkerHeartbeat.accountKeyIds(context))) {
                    MigrationDueAlarmScheduler(context).cancelLegacy(accountKeyId)
                }
            }
            true
        }
        check(removed == true) { "Migration in progress" }
    }

    override suspend fun cancelMigrationWork(accountKeyId: String?) {
        val notification = pendingNotification.value
        if (notification != null && (accountKeyId == null || accountKeyId == notification.accountKey)) {
            pendingNotification.compareAndSet(notification, null)
        }
        val scheduler = MigrationScheduler(context)
        if (accountKeyId == null) {
            scheduler.cancelWalletWorkAndWait()
            migrationLiveDriver.stopAll()
            checkMigrationRecovery.awaitIdle()
            migrationDriveOnce.awaitIdle()
            pendingSchedule.clear()
            pendingSignatures.clear()
        }
        val keys = accountKeyId?.let(::listOf) ?: (
            accountDataSource.membership.value?.ids.orEmpty().map { it.toStorageKeyId() } +
                MigrationWorkerHeartbeat.accountKeyIds(context)
            ).distinct()
        keys.forEach { key ->
            scheduler.cancel(key)
            migrationNotifier.cancel(key)
            migrationNotifier.cancelStepDue(key)
        }
        if (accountKeyId == null) {
            val alarms = MigrationDueAlarmScheduler(context)
            keys.forEach(alarms::cancelLegacy)
            migrationNotifier.cancelWalletAlerts()
        }
        migrationLog("AppHooks: cancelled migration work (accounts=${keys.size}, sweep=${accountKeyId == null})")
    }

    private class MigrationNotification(
        val accountKey: String,
        val walletGeneration: Long,
        private val atTap: Long,
    ) {
        // Only accessed under notificationDelivery. Wait for account rows to reflect a completed write.
        private var savedRevision: Long? = null

        suspend fun selectOnce(accounts: AccountDataSource, target: WalletAccount, pending: () -> Boolean) {
            if (savedRevision != null) return
            // The preference write runs off Main. Keep navigator reads on Main.
            val delivery = currentCoroutineContext().job
            // A pause can cancel delivery while storage is committing. Keep the receipt for resume,
            // but never admit a new write after the originating delivery is cancelled.
            withContext(NonCancellable) {
                savedRevision = accounts.selectAccountIfAllowed(target, walletGeneration) {
                    delivery.isActive && pending()
                }
            }
        }

        fun superseded(revision: Long): Boolean {
            // An odd revision marks a preference write already admitted when the user tapped.
            val committed = savedRevision ?: return revision != atTap && revision != atTap + atTap % 2L
            return revision != committed
        }
    }

    private companion object {
        val ACCOUNT_KEY = Regex("[0-9a-fA-F]{32}")
    }
}

class MigrationNavigatorImpl(
    private val navigationRouter: NavigationRouter,
) : MigrationNavigator {
    override fun forwardToRestartMigration() = navigationRouter.forward(MigrationRestartArgs)
}

class MigrationNavContributorImpl : MigrationNavContributor {
    override fun contribute(navGraphBuilder: NavGraphBuilder) {
        with(navGraphBuilder) {
            composable<MigrationSetupArgs> { MigrationSetupScreen(it.id) }
            composable<MigrationHowItWorksArgs> { MigrationHowItWorksScreen(it.toRoute(), it.id) }
            composable<MigrationReviewArgs> { MigrationReviewScreen(it.toRoute(), it.id) }
            composable<MigrationKeystoneSignArgs> { MigrationKeystoneSignScreen(it.toRoute(), it.id) }
            composable<MigrationKeystoneScanArgs> { MigrationKeystoneScanScreen(it.toRoute(), it.id) }
            composable<MigrationBatteryArgs> { MigrationBatteryScreen(it.toRoute()) }
            composable<MigrationNotificationArgs> { MigrationNotificationScreen(it.toRoute()) }
            dialogComposable<MigrationPrivacyArgs> { MigrationPrivacyScreen(it.toRoute()) }
            dialogComposable<MigrationCustomServerTorArgs> { MigrationCustomServerTorScreen(it.toRoute()) }
            dialogComposable<MigrationTorFailureArgs> { MigrationTorFailureScreen(it.id) }
            dialogComposable<MigrationLockExplainerArgs> { MigrationLockExplainerScreen() }
            composable<MigrationSendingArgs> { MigrationProgressScreen() }
            composable<MigrationSuccessArgs> { MigrationSuccessScreen(it.toRoute()) }
            composable<MigrationScheduledArgs> { MigrationScheduledScreen(it.id) }
            composable<MigrationCompleteArgs> { MigrationCompleteScreen(it.toRoute(), it.id) }
            composable<MigrationProgressArgs> { MigrationProgressScreen() }
            composable<MigrationAccountProgressArgs> { MigrationProgressScreen(it.toRoute()) }
            composable<MigrationTransferInvalidArgs> { MigrationTransferInvalidScreen(it.id) }
            composable<MigrationRestartArgs> { MigrationRestartScreen(it.id) }
        }
    }
}

class MigrationDebugActionsImpl(
    private val restartMigrationUseCase: RestartMigrationUseCase,
    private val accountDataSource: AccountDataSource,
    private val pendingMigrationTorFailureStorageProvider: PendingMigrationTorFailureStorageProvider,
    private val migrationNotifier: MigrationNotifier,
) : MigrationDebugActions {
    // Promoted to the production RestartMigrationUseCase (see its kdoc) so there is a single
    // orchestration for both the debug action and the user-facing "Restart Migration" flow.
    override suspend fun restartMigration(): String {
        return if (restartMigrationUseCase()) {
            "Migration reset. Propose a new migration to test."
        } else {
            "Migration reset could not start. Check the active wallet."
        }
    }

    // Reproduces spec §6.2's "background Tor failure" state (MigrationWorker's non-retryable
    // NetworkError-while-useTor branch), using the real account-scoped flag and notification.
    override suspend fun simulateTorFailure(): String {
        val accountKeyId =
            accountDataSource
                .getSelectedAccount()
                .sdkAccount.accountUuid
                .toStorageKeyId()
        pendingMigrationTorFailureStorageProvider.store(accountKeyId, true)
        migrationNotifier.notifyMigrationTorFailure(accountKeyId)
        return "Pending Tor failure flag set. Open Home or tap the notification to check migration progress."
    }
}

// Stay cancellable while waiting. Once deletion starts, drain the SDK write and local cleanup
// together, even if observing the missing account closes the screen that requested it.
internal suspend fun WalletWriteAccess.commitAccountRemoval(
    generation: Long,
    delete: suspend () -> Unit,
    retire: suspend () -> Unit,
) {
    val committed = write(generation) {
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            delete()
            retire()
        }
        true
    }
    check(committed == true) { "Wallet unavailable" }
}
