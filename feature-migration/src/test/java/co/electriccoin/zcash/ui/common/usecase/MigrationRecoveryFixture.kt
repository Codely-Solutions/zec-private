package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import cash.z.ecc.android.sdk.MigrationNextAction
import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.fixture.AccountFixture
import cash.z.ecc.android.sdk.model.PersistableWallet
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AccountMembership
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.screen.migration.progress.MigrationProgressArgs
import co.electriccoin.zcash.work.MigrationLiveDriver
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow

internal abstract class MigrationRecoveryFixture {
    protected val testSdkAccount =
        AccountFixture.new(
            accountUuid = UUID.fromString("00000000-0000-0000-0000-000000000001")
        )
    protected val testWalletAccount: WalletAccount =
        mockk(relaxed = true) {
            every { sdkAccount } returns testSdkAccount
            every { isSpendable } returns true
            every { isSelected } returns true
        }
    protected val ownerKey = testSdkAccount.accountUuid.toStorageKeyId()

    /** A single not-yet-sent transfer, [action] controlling whether it reads as broadcast-ready. */
    protected fun transferState(action: MigrationNextAction?) =
        MigrationTransferState(
            id = 1L,
            isTransfer = true,
            isSent = false,
            isProved = action == MigrationNextAction.BROADCAST,
            scheduledHeight = 100L,
            anchorBoundaryHeight = null,
            ready = action != null,
            action = action,
        )

    protected fun roster(rows: List<WalletAccount>) = AccountMembership(
        ids = rows.map { it.sdkAccount.accountUuid },
        canConnectKeystone = false,
        canConnectLedger = false,
        spendableIds = rows.filter { it.isSpendable }.map { it.sdkAccount.accountUuid },
    )

    protected fun useCase(
        sdk: OrchardMigrationSdk?,
        navigationRouter: NavigationRouter,
        pendingMigrationTorFailure: Boolean = false,
        torEnabled: Boolean = true,
        pendingMigrationTorFailureStorageProvider: PendingMigrationTorFailureStorageProvider =
            mockk(relaxed = true) {
                coEvery { this@mockk.get(any()) } returns pendingMigrationTorFailure
            },
        // Default: the worker is already RUNNING in tests so the reconciliation branch is a no-op,
        // keeping existing test behaviour unchanged. Override to test reconciliation explicitly.
        getWorkerRunState: suspend (String) -> MigrationWorkerRunState = { MigrationWorkerRunState.RUNNING },
        scheduleNow: suspend (String) -> Unit = {},
        migrationLiveDriver: MigrationLiveDriver = mockk(relaxed = true),
        isResetPending: () -> Boolean = { false },
        resetPending: MutableStateFlow<Boolean> = MutableStateFlow(false),
        walletRead: (suspend () -> PersistableWallet?)? = null,
        accounts: List<WalletAccount> = if (sdk != null) listOf(testWalletAccount) else emptyList(),
        visibleAccounts: MutableStateFlow<List<WalletAccount>?> = MutableStateFlow(accounts),
        members: MutableStateFlow<AccountMembership?> = MutableStateFlow(visibleAccounts.value?.let(::roster)),
        getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase =
            mockk<GetOrchardMigrationSdkUseCase> {
                if (sdk != null) {
                    coEvery { forRegisteredOwner(any()) } returns sdk
                    coEvery { fromHydratedAccounts(any()) } returns sdk
                }
            },
    ) = RecoveryFixture(
        CheckMigrationRecoveryUseCase(
            getOrchardMigrationSdk = getOrchardMigrationSdk,
            persistableWalletProvider =
                mockk<PersistableWalletProvider>(relaxed = true) {
                    coEvery { getPersistableWallet() } coAnswers {
                        if (walletRead != null) walletRead() else if (sdk != null) mockk(relaxed = true) else null
                    }
                },
            pendingMigrationTorFailureStorageProvider = pendingMigrationTorFailureStorageProvider,
            accountDataSource =
                mockk<AccountDataSource>(relaxed = true) {
                    every { allAccounts } returns visibleAccounts
                    every { membership } returns members
                },
            context = mockk<Context>(relaxed = true),
            migrationTor = mockk { coEvery { this@mockk.get(any<String>()) } returns torEnabled },
            getWorkerRunState = getWorkerRunState,
            scheduleNow = scheduleNow,
            migrationLiveDriver = migrationLiveDriver,
            isResetPending = isResetPending,
            resetPending = resetPending,
        ),
        navigationRouter,
    )

    protected class RecoveryFixture(
        private val recovery: CheckMigrationRecoveryUseCase,
        private val router: NavigationRouter,
    ) {
        suspend operator fun invoke() = recovery({ true }) {
            router.replaceAll(MigrationProgressArgs)
            true
        }

        suspend fun repairScheduledWork() = recovery.repairScheduledWork()

        suspend fun awaitIdle() = recovery.awaitIdle()
    }
}
