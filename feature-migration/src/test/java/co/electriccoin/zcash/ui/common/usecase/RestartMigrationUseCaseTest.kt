package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.fixture.AccountFixture
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.migration.sim.FakeOrchardMigrationSdk
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.MigrationTransferStateRepository
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPczts
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPcztsRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.PendingMigrationScheduleRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.RestartMigrationScheduleRepository
import co.electriccoin.zcash.work.MigrationDriveOnce
import co.electriccoin.zcash.work.MigrationLiveDriver
import co.electriccoin.zcash.work.MigrationScheduler
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class RestartMigrationUseCaseTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun revisionAloneExpiresSigningWithoutAnotherFrame() = runTest {
        val selected = account(UUID.fromString("00000000-0000-0000-0000-0000000000a3"))
        val revision = MutableStateFlow(0L)
        val source = mockk<AccountDataSource> {
            every { allAccounts } returns MutableStateFlow(listOf(selected))
            every { selectionRevision } answers { revision.value }
            every { selectionChecks } returns revision.map { Unit }
        }
        val writes = writes(source, selected.sdkAccount.accountUuid.toStorageKeyId(), mockk())
        val owner = checkNotNull(writes.captureSelected())
        val changes = async { writes.observeCurrent(owner).take(2).toList() }
        runCurrent()
        revision.value++
        kotlin.test.assertEquals(listOf(true, false), changes.await())
    }

    private fun idleDrive() = mockk<MigrationDriveOnce>(relaxed = true) {
        coEvery { withIdleDrive<Boolean?>(any()) } coAnswers { firstArg<suspend () -> Boolean?>()() }
    }

    private fun writes(
        accounts: AccountDataSource,
        key: String,
        sdk: OrchardMigrationSdk,
        wallet: WalletWriteAccess = WalletWriteAccess(),
    ) = MigrationWalletWrites(
        accounts, mockk { coEvery { fromHydratedAccounts(key) } returns sdk }, wallet, idleDrive(),
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun resetDrainsAnAdmittedRestartBeforeLeavingTheWallet() = runTest {
        val selected = account(UUID.fromString("00000000-0000-0000-0000-0000000000a3"))
        val accountKeyId = selected.sdkAccount.accountUuid.toStorageKeyId()
        val sdkEntered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { clearMigration() } coAnswers {
                sdkEntered.complete(Unit)
                release.await()
            }
        }
        val dataSource = mockk<AccountDataSource> {
            every { allAccounts } returns MutableStateFlow(listOf(selected))
            every { selectionRevision } returns 0L
            coEvery { isCommittedSelection(selected) } returns true
        }
        val wallet = WalletWriteAccess()
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        val useCase = RestartMigrationUseCase(
            migrationScheduler = mockk(relaxed = true),
            pendingMigrationTorFailureStorageProvider = mockk(relaxed = true),
            restartMigrationScheduleRepository = mockk(relaxed = true),
            pendingSchedule = mockk(relaxed = true),
            pendingKeystoneMigrationPcztsRepository = mockk(relaxed = true),
            migrationNotifier = notifier,
            migrationLiveDriver = mockk(relaxed = true),
            migrationTransferStateRepository = mockk(relaxed = true),
            writes = writes(dataSource, accountKeyId, sdk, wallet),
        )

        val restart = async { useCase() }
        sdkEntered.await()
        val reset = async { wallet.beginReset() }
        runCurrent()
        assertFalse(reset.isCompleted)
        assertFalse(useCase())
        release.complete(Unit)
        assertTrue(restart.await())
        reset.await()

        coVerify(exactly = 1) { sdk.clearMigration() }
        verify(exactly = 1) { notifier.cancel(accountKeyId) }
    }

    @Test
    fun changedAccountDuringSdkLookupPreventsTheOldRestart() = runTest {
        val original = account(UUID.fromString("00000000-0000-0000-0000-0000000000a4"))
        val replacement = account(UUID.fromString("00000000-0000-0000-0000-0000000000a5"))
        val accountKey = original.sdkAccount.accountUuid.toStorageKeyId()
        val accounts = MutableStateFlow(listOf(original))
        val dataSource = mockk<AccountDataSource> {
            every { allAccounts } returns accounts
            every { selectionRevision } returns 0L
            coEvery { isCommittedSelection(original) } returns true
        }
        val resolving = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        val lookup = mockk<GetOrchardMigrationSdkUseCase> {
            coEvery { fromHydratedAccounts(accountKey) } coAnswers {
                resolving.complete(Unit)
                release.await()
                sdk
            }
        }
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        val restart = RestartMigrationUseCase(
            migrationScheduler = mockk(relaxed = true),
            pendingMigrationTorFailureStorageProvider = mockk(relaxed = true),
            restartMigrationScheduleRepository = mockk(relaxed = true),
            pendingSchedule = mockk(relaxed = true),
            pendingKeystoneMigrationPcztsRepository = mockk(relaxed = true),
            migrationNotifier = notifier,
            migrationLiveDriver = mockk(relaxed = true),
            migrationTransferStateRepository = mockk(relaxed = true),
            writes = MigrationWalletWrites(dataSource, lookup, WalletWriteAccess(), idleDrive()),
        )
        val result = async { restart() }
        resolving.await()
        accounts.value = listOf(replacement)
        release.complete(Unit)

        assertFalse(result.await())
        coVerify(exactly = 0) { sdk.clearMigration() }
        verify(exactly = 0) { notifier.cancel(any()) }
    }

    @Test
    fun restartWriteUsesAuthoritativeSelectionAndRejectsAnOldCapturedRevision() = runTest {
        val shown = account(UUID.fromString("00000000-0000-0000-0000-0000000000a6"))
        val key = shown.sdkAccount.accountUuid.toStorageKeyId()
        var revision = 0L
        var committedSelection = false
        val dataSource = mockk<AccountDataSource> {
            every { allAccounts } returns MutableStateFlow(listOf(shown))
            every { selectionRevision } answers { revision }
            coEvery { isCommittedSelection(shown) } answers { committedSelection }
        }
        val sdk = mockk<OrchardMigrationSdk>()
        val access = writes(dataSource, key, sdk)
        val previous = checkNotNull(access.captureSelected())

        assertNull(access.mutate<Boolean>(previous) { error("Stale projected selection entered native work") })
        committedSelection = true
        revision += 2
        assertNull(access.mutate<Boolean>(previous) { error("Superseded selection revision entered native work") })

        val current = checkNotNull(access.captureSelected())
        assertTrue(access.mutate(current) { it === sdk } == true)
    }

    /** Matches [co.electriccoin.zcash.ui.common.provider.MigrationTorPreferenceAccountScopingTest]'s
     *  own `account()` helper: a minimal [WalletAccount] stub with a stable, distinct accountUuid. */
    private fun account(uuid: UUID): WalletAccount =
        mockk(relaxed = true) {
            every { sdkAccount } returns AccountFixture.new(accountUuid = uuid)
            every { isSelected } returns true
        }

    @Test
    fun `invoke clears the run and clears all scheduled work for the selected account`() =
        checkCleanup(markerFails = false)

    @Test
    fun failedMarkerClearStillRetiresRestartScheduleAndNotifications() = checkCleanup(markerFails = true)

    private fun checkCleanup(markerFails: Boolean) =
        runTest {
            val selected = account(UUID.fromString("00000000-0000-0000-0000-0000000000a1"))
            val accountKeyId = selected.sdkAccount.accountUuid.toStorageKeyId()

            // Seed the fake with an in-progress run so clearMigration has something to clear.
            val fakeSdk =
                FakeOrchardMigrationSdk().apply {
                    addTx(
                        FakeOrchardMigrationSdk.SimTx(
                            id = 1L,
                            isTransfer = true,
                            layer = 0,
                            scheduledHeight = 10L,
                            anchorBoundary = null,
                        )
                    )
                }

            val accountDataSource =
                mockk<AccountDataSource> {
                    every { allAccounts } returns MutableStateFlow(listOf(selected))
                    every { selectionRevision } returns 0L
                    coEvery { isCommittedSelection(selected) } returns true
                }
            val scheduler = mockk<MigrationScheduler>(relaxed = true)
            val torFailure = mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true)
            if (markerFails) coEvery { torFailure.store(accountKeyId, false) } throws java.io.IOException("disk full")
            val restartSchedule = mockk<RestartMigrationScheduleRepository>(relaxed = true)
            val keystonePczt = PendingKeystoneMigrationPcztsRepositoryImpl()
            keystonePczt.set(accountKeyId, mockk())
            val pending = PendingMigrationScheduleRepositoryImpl()
            pending.set(accountKeyId, mockk(), null)
            val notifier = mockk<MigrationNotifier>(relaxed = true)
            val liveDriver = mockk<MigrationLiveDriver>(relaxed = true)
            val transferStateRepository = mockk<MigrationTransferStateRepository>(relaxed = true)

            val writer = writes(accountDataSource, accountKeyId, fakeSdk)
            val useCase =
                RestartMigrationUseCase(
                    migrationScheduler = scheduler,
                    pendingMigrationTorFailureStorageProvider = torFailure,
                    restartMigrationScheduleRepository = restartSchedule,
                    pendingSchedule = pending,
                    pendingKeystoneMigrationPcztsRepository = keystonePczt,
                    migrationNotifier = notifier,
                    migrationLiveDriver = liveDriver,
                    migrationTransferStateRepository = transferStateRepository,
                    writes = writer,
                )

            val owner = checkNotNull(writer.captureSelected())
            val plan = migrationSnapshotFrom(checkNotNull(fakeSdk.getMigrationTransferStates()), 10L, 75L, null)
            val replaced = plan.copy(transfers = listOf(plan.transfers.single().copy(id = 99L)))
            assertFalse(useCase.restartReviewed(owner, replaced) { true })
            var allowed = true
            assertFalse(useCase.restartReviewed(owner, plan) { allowed.also { allowed = false } })
            assertFalse(fakeSdk.clearMigrationCalled)
            assertTrue(useCase.restartReviewed(owner, plan) { true })

            assertTrue(fakeSdk.clearMigrationCalled)
            verify { scheduler.cancel(accountKeyId) }
            coVerify { torFailure.store(accountKeyId, false) }
            verify { restartSchedule.consume(accountKeyId) }
            assertNull(pending.peek(accountKeyId))
            assertNull(keystonePczt.get(accountKeyId))
            verify { notifier.cancelStepDue(accountKeyId) }
            verify { notifier.cancel(accountKeyId) }
            verify { liveDriver.stop(accountKeyId) }
            verify { transferStateRepository.clear(accountKeyId) }
        }

    @Test
    fun `invoke stops the live driver before clearing the cache`() =
        runTest {
            // Pins the intended call order at the use-case level — NOT a proof that the
            // publish/clear race is closed (mocks model no coroutine suspension timing, so they
            // can't). stop() is cooperative cancellation: a loop already inside
            // publishFreshReadout's synchronous tail (past its last SDK read, before the
            // repository.publish() call) can still land that publish after both stop() and clear()
            // return regardless of this order. This ordering only reliably helps the common case —
            // the loop asleep in delay() — see MigrationLiveDriver.stop()'s own kdoc.
            val selected = account(UUID.fromString("00000000-0000-0000-0000-0000000000a2"))
            val accountKeyId = selected.sdkAccount.accountUuid.toStorageKeyId()
            val fakeSdk = FakeOrchardMigrationSdk()
            val accountDataSource =
                mockk<AccountDataSource> {
                    every { allAccounts } returns MutableStateFlow(listOf(selected))
                    every { selectionRevision } returns 0L
                    coEvery { isCommittedSelection(selected) } returns true
                }
            val liveDriver = mockk<MigrationLiveDriver>(relaxed = true)
            val transferStateRepository = mockk<MigrationTransferStateRepository>(relaxed = true)
            val callOrder = mutableListOf<String>()
            every { liveDriver.stop(accountKeyId) } answers { callOrder.add("stop") }
            every { transferStateRepository.clear(accountKeyId) } answers { callOrder.add("clear") }

            val other = mockk<PendingKeystoneMigrationPczts>()
            val rounds = PendingKeystoneMigrationPcztsRepositoryImpl().apply { set("other", other) }
            val pending = PendingMigrationScheduleRepositoryImpl().apply { set("other", mockk(), null) }
            val useCase =
                RestartMigrationUseCase(
                    migrationScheduler = mockk(relaxed = true),
                    pendingMigrationTorFailureStorageProvider = mockk(relaxed = true),
                    restartMigrationScheduleRepository = mockk(relaxed = true),
                    pendingSchedule = pending,
                    pendingKeystoneMigrationPcztsRepository = rounds,
                    migrationNotifier = mockk(relaxed = true),
                    migrationLiveDriver = liveDriver,
                    migrationTransferStateRepository = transferStateRepository,
                    writes = writes(accountDataSource, accountKeyId, fakeSdk),
                )

            useCase()

            kotlin.test.assertEquals(listOf("stop", "clear"), callOrder)
            assertTrue(rounds.get("other") === other)
            assertTrue(pending.peek("other") != null)
        }
}
