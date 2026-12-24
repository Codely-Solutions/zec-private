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
import co.electriccoin.zcash.ui.common.repository.PendingMigrationTorFailureDecisionRepository
import co.electriccoin.zcash.ui.common.usecase.CheckMigrationRecoveryUseCase
import co.electriccoin.zcash.ui.common.usecase.DebugStartMigrationE2EUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.OnMigrationSyncCompletedUseCase
import co.electriccoin.zcash.ui.common.usecase.RestartMigrationUseCase
import co.electriccoin.zcash.ui.dialogComposable
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import co.electriccoin.zcash.ui.screen.home.HomeArgs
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration

class MigrationGateImpl(
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    private val gateBypassStorage: MigrationGateBypassStorageProvider,
) : MigrationGate {
    // Engine state IS the gate now — no app-side plan marker exists. Selected-account scoped
    // (matches the sync it gates).
    // TODO [#0]: see post-adoption task C2 for the any-account variant.
    //
    // Both methods guard their state read (2026-08-07 Fable review): this had been unguarded, and
    // isRestartAvailable() is called from AdvancedSettingsVM's bare `viewModelScope.launch` (no
    // LCE, no try/catch of its own) — a "database is locked" throw there would crash the app
    // straight from the Settings screen. isMigrationActive() is called from SyncWorker.doWork()
    // every scheduled background-sync run; a throw there would just fail that one worker run
    // (WorkManager retries), but is guarded the same way for consistency and to avoid a spurious
    // retry loop on a transient DB-lock read.
    //
    // getMigrationStateUnreconciled(), not getMigrationState(): a gate never mutates (2026-08-07
    // read/write-separation design) — a just-mined final transfer this account hasn't reconciled
    // yet keeps the gate conservative for at most one drive-loop publish cycle, which fails safe
    // (sync stays gated slightly longer, never the reverse).
    override suspend fun isMigrationActive(): Boolean =
        runCatching {
            getOrchardMigrationSdk().getMigrationStateUnreconciled() is cash.z.ecc.android.sdk.MigrationState.InProgress
        }.getOrDefault(false)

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
        val selected = accountDataSource.allAccounts.value?.firstOrNull { it.isSelected }
            ?.takeIf { isCurrentEngine() } ?: return
        onMigrationSyncCompleted(selected.sdkAccount.accountUuid.toStorageKeyId(), isCurrentEngine)
    }
}

class MigrationAppHooksImpl(
    private val checkMigrationRecovery: CheckMigrationRecoveryUseCase,
    private val debugStartMigrationE2E: DebugStartMigrationE2EUseCase,
    private val accountDataSource: AccountDataSource,
    private val migrationNotifier: MigrationNotifier,
    private val context: Context,
    private val migrationLiveDriver: MigrationLiveDriver,
    private val migrationDriveOnce: MigrationDriveOnce,
    private val resetProgress: ResetProgressStore,
    private val walletWriteAccess: WalletWriteAccess,
    private val pendingSchedule: PendingMigrationScheduleRepository,
    private val pendingSignatures: PendingKeystoneMigrationPcztsRepository,
    private val pendingTorDecision: PendingMigrationTorFailureDecisionRepository,
) : MigrationAppHooks {
    private val pendingNotification = MutableStateFlow<MigrationNotification?>(null)
    private val notificationDelivery = Mutex()
    override val notificationChanges = combine(pendingNotification, accountDataSource.allAccounts) { _, _ -> Unit }

    override fun handleIntent(
        intent: Intent,
        scope: CoroutineScope
    ): Boolean =
        when {
            BuildConfig.DEBUG &&
                intent.getBooleanExtra(DebugStartMigrationE2EUseCase.EXTRA_START_MIGRATION, false) -> {
                // Debug-only E2E driver: reset + commit a fresh AUTOMATIC plan from adb, no UI taps.
                scope.launch { debugStartMigrationE2E() }
                true
            }

            !addressedToMainActivity(intent) -> false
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
        val request = MigrationNotification(key, walletWriteAccess.token())
        pendingNotification.value = request
        workerScope?.launch { kickScheduledTransfer(request) }
        return true
    }

    @Suppress("TooGenericExceptionCaught") // WorkManager and SDK reads can fail independently of opening the app.
    private suspend fun kickScheduledTransfer(request: MigrationNotification) {
        try {
            val accountPresent = accountDataSource.getAllAccounts().any {
                it.sdkAccount.accountUuid.toStorageKeyId() == request.accountKey
            }
            if (accountPresent) walletWriteAccess.write(request.walletGeneration) {
                MigrationScheduler.whileWalletWorkAvailable(context) {
                    if (MigrationWorkerHeartbeat.wakeId(context, request.accountKey) != null) {
                        MigrationScheduler(context).schedule(request.accountKey, Duration.ZERO)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            migrationLog("Migration notification could not schedule work (${e.javaClass.simpleName}).")
        }
    }

    @Suppress("TooGenericExceptionCaught") // A storage or navigation failure must leave the wallet usable.
    override suspend fun presentNotification(
        canPresent: () -> Boolean,
        navigate: suspend (NavigationCommand.ReplaceAll, () -> Boolean) -> Boolean,
    ): Unit = notificationDelivery.withLock {
        val request = pendingNotification.value ?: return@withLock
        val accounts = accountDataSource.allAccounts.value ?: return@withLock
        val target = accounts.firstOrNull { it.sdkAccount.accountUuid.toStorageKeyId() == request.accountKey }
        if (target == null || !ownsWallet(request)) {
            pendingNotification.compareAndSet(request, null)
            return@withLock
        }
        val stillPresent = {
            canPresent() && pendingNotification.value === request && ownsWallet(request)
        }
        if (!stillPresent()) return@withLock
        try {
            if (target.isSelected) {
                val canOpen = {
                    stillPresent() && accountDataSource.allAccounts.value.orEmpty().any {
                        it.isSelected && it.sdkAccount.accountUuid.toStorageKeyId() == request.accountKey
                    }
                }
                val progress = MigrationAccountProgressArgs(request.accountKey)
                val command = NavigationCommand.ReplaceAll(listOf(HomeArgs, progress))
                if (navigate(command, canOpen)) {
                    pendingNotification.compareAndSet(request, null)
                }
            } else {
                accountDataSource.selectAccount(target)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            pendingNotification.compareAndSet(request, null)
            migrationLog("Migration notification could not open progress (${e.javaClass.simpleName}).")
        }
    }

    private fun ownsWallet(request: MigrationNotification): Boolean =
        request.walletGeneration == walletWriteAccess.token() && !resetProgress.isPending.value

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
            val command = NavigationCommand.ReplaceAll(listOf(HomeArgs, MigrationAccountProgressArgs(owner)))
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
            currentCoroutineContext().ensureActive()
            check(walletWriteAccess.permits(generation)) { "Wallet unavailable" }
            val known = accountDataSource.allAccounts.value.orEmpty().map { it.sdkAccount.accountUuid.toStorageKeyId() }
            delete()
            withContext(NonCancellable) {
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
            pendingTorDecision.clear()
        }
        val keys = accountKeyId?.let(::listOf) ?: (
            accountDataSource.allAccounts.value.orEmpty().map { it.sdkAccount.accountUuid.toStorageKeyId() } +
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

    private class MigrationNotification(val accountKey: String, val walletGeneration: Long)

    private companion object {
        val ACCOUNT_KEY = Regex("[0-9a-fA-F]{32}")
    }
}

class MigrationNavigatorImpl(
    private val navigationRouter: NavigationRouter,
) : MigrationNavigator {
    override fun backToMigrationReview() = navigationRouter.backTo(MigrationReviewArgs::class)

    override fun forwardToRestartMigration() = navigationRouter.forward(MigrationRestartArgs)
}

class MigrationNavContributorImpl : MigrationNavContributor {
    override fun contribute(navGraphBuilder: NavGraphBuilder) {
        with(navGraphBuilder) {
            composable<MigrationSetupArgs> { MigrationSetupScreen(it.id) }
            composable<MigrationHowItWorksArgs> { MigrationHowItWorksScreen() }
            composable<MigrationReviewArgs> { MigrationReviewScreen(it.toRoute(), it.id) }
            composable<MigrationKeystoneSignArgs> { MigrationKeystoneSignScreen(it.toRoute()) }
            composable<MigrationKeystoneScanArgs> { MigrationKeystoneScanScreen(it.toRoute()) }
            composable<MigrationBatteryArgs> { MigrationBatteryScreen(it.toRoute()) }
            composable<MigrationNotificationArgs> { MigrationNotificationScreen(it.toRoute()) }
            dialogComposable<MigrationPrivacyArgs> { MigrationPrivacyScreen(it.toRoute()) }
            dialogComposable<MigrationCustomServerTorArgs> { MigrationCustomServerTorScreen(it.toRoute()) }
            dialogComposable<MigrationTorFailureArgs> { MigrationTorFailureScreen(it.id) }
            dialogComposable<MigrationLockExplainerArgs> { MigrationLockExplainerScreen() }
            composable<MigrationSendingArgs> { MigrationProgressScreen() }
            composable<MigrationSuccessArgs> { MigrationSuccessScreen(it.toRoute()) }
            composable<MigrationScheduledArgs> { MigrationScheduledScreen() }
            composable<MigrationCompleteArgs> { MigrationCompleteScreen(it.toRoute(), it.id) }
            composable<MigrationProgressArgs> { MigrationProgressScreen() }
            composable<MigrationAccountProgressArgs> { MigrationProgressScreen(it.toRoute()) }
            composable<MigrationTransferInvalidArgs> { MigrationTransferInvalidScreen() }
            composable<MigrationRestartArgs> { MigrationRestartScreen() }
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
