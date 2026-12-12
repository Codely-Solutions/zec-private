package co.electriccoin.zcash.ui.common.usecase

import java.io.IOException
import cash.z.ecc.android.sdk.fixture.AccountFixture
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.migration.MigrationBroadcastRecovery
import co.electriccoin.zcash.ui.common.model.migration.sim.FakeOrchardMigrationSdk
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.MigrationTransferStateRepository
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPcztsRepository
import co.electriccoin.zcash.ui.common.repository.RestartMigrationScheduleRepository
import co.electriccoin.zcash.work.MigrationDriveOnce
import co.electriccoin.zcash.work.MigrationLiveDriver
import co.electriccoin.zcash.work.MigrationScheduler
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RestartMigrationUseCaseTest {
    /** Matches [co.electriccoin.zcash.ui.common.provider.MigrationTorPreferenceAccountScopingTest]'s
     *  own `account()` helper: a minimal [WalletAccount] stub with a stable, distinct accountUuid. */
    private fun account(uuid: UUID): WalletAccount =
        mockk(relaxed = true) {
            every { sdkAccount } returns AccountFixture.new(accountUuid = uuid)
            every { isSelected } returns true
        }

    @Test
    fun `journal retry finishes the original retirement without a second native clear`() = runTest {
        for (retry in CleanupRetry.entries) {
            val selected = account(UUID.fromString("00000000-0000-0000-0000-0000000000a1"))
            val accountKeyId = selected.sdkAccount.accountUuid.toStorageKeyId()

            // Seed the fake with an in-progress run so clearMigration has something to clear.
            val fakeSdk =
                spyk(FakeOrchardMigrationSdk().apply {
                    addTx(
                        FakeOrchardMigrationSdk.SimTx(
                            id = 1L,
                            isTransfer = true,
                            layer = 0,
                            scheduledHeight = 10L,
                            anchorBoundary = null,
                        )
                    )
                })

            var selectionCurrent = true
            var changeSelectionOnRead = false
            val selection = mockk<ConfirmedAccountSelection> {
                every { canOperate() } answers { selectionCurrent }
            }
            val accountDataSource =
                mockk<AccountDataSource> {
                    coEvery { getSelectedAccount() } returns selected
                    every { allAccounts } returns MutableStateFlow(listOf(selected))
                    coEvery { confirmSelection(selected) } answers { selection.takeIf { selectionCurrent } }
                }
            val scheduler = mockk<MigrationScheduler>(relaxed = true)
            val torFailure = mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true)
            val original = MigrationBroadcastRecovery.legacy.copy(id = "original")
            val replacement = original.copy(id = "replacement")
            var saved: MigrationBroadcastRecovery? = original
            var writes = 0
            coEvery { torFailure.readRecovery(accountKeyId) } answers {
                if (changeSelectionOnRead) selectionCurrent = false
                saved
            }
            coEvery { torFailure.retireRecovery(accountKeyId) } coAnswers {
                if (++writes == 1) throw IOException("Synthetic preference commit failure")
                saved = null
            }
            val restartSchedule = mockk<RestartMigrationScheduleRepository>(relaxed = true)
            val keystonePczt = mockk<PendingKeystoneMigrationPcztsRepository>(relaxed = true)
            val notifier = mockk<MigrationNotifier>(relaxed = true)
            val liveDriver = mockk<MigrationLiveDriver>(relaxed = true)
            val transferStateRepository = mockk<MigrationTransferStateRepository>(relaxed = true)
            val wallet = WalletWriteAccess()

            val useCase =
                RestartMigrationUseCase(
                    accountDataSource = accountDataSource,
                    getOrchardMigrationSdk =
                        mockk<GetOrchardMigrationSdkUseCase> {
                            coEvery { fromHydratedAccounts(accountKeyId) } returns fakeSdk
                        },
                    migrationScheduler = scheduler,
                    pendingMigrationTorFailureStorageProvider = torFailure,
                    restartMigrationScheduleRepository = restartSchedule,
                    pendingKeystoneMigrationPcztsRepository = keystonePczt,
                    migrationNotifier = notifier,
                    migrationLiveDriver = liveDriver,
                    migrationTransferStateRepository = transferStateRepository,
                    drive = mockk<MigrationDriveOnce> {
                        every { permitsForeground(accountKeyId) } returns true
                        coEvery { withExclusiveAccess<Boolean>(any(), any()) } coAnswers {
                            secondArg<suspend () -> Boolean>().invoke()
                        }
                    },
                    pendingSchedule = mockk(relaxed = true),
                    walletWriteAccess = wallet,
                )

            val reviewed = checkNotNull(fakeSdk.getMigrationTransferStates()).reviewedRows()
            val recovery = MigrationDriveOnce.captureRecoveryPlan(accountKeyId)
            val different = reviewed.map { it.copy(scheduledHeight = it.scheduledHeight + 1) }
            val attempt = RestartMigrationUseCase.Attempt()

            // The displayed row remains selected while the persisted selection moves.
            selectionCurrent = false
            assertFalse(useCase.restartReviewed(accountKeyId, reviewed, attempt) { true })
            selectionCurrent = true
            changeSelectionOnRead = true
            assertFalse(useCase.restartReviewed(accountKeyId, reviewed, attempt) { true })
            assertFalse(fakeSdk.clearMigrationCalled)
            assertTrue(recovery())
            assertEquals(original, saved)
            verify(exactly = 0) { scheduler.cancel(accountKeyId) }

            selectionCurrent = true
            changeSelectionOnRead = false
            assertFalse(useCase.restartReviewed(accountKeyId, different, attempt) { true })
            kotlin.test.assertFalse(fakeSdk.clearMigrationCalled)
            assertTrue(recovery())
            assertFailsWith<IOException> { useCase.restartReviewed(accountKeyId, reviewed, attempt) { true } }

            assertTrue(fakeSdk.clearMigrationCalled)
            kotlin.test.assertFalse(recovery())
            assertEquals(original, saved)
            assertFalse(useCase.restartReviewed(accountKeyId, reviewed, attempt) { false })
            changeSelectionOnRead = true
            assertFalse(useCase.restartReviewed(accountKeyId, reviewed, attempt) { true })
            assertEquals(1, writes)
            changeSelectionOnRead = false
            selectionCurrent = true
            when (retry) {
                CleanupRetry.SAME -> {
                    assertTrue(useCase.restartReviewed(accountKeyId, reviewed, attempt) { true })
                    assertEquals(null, saved)
                    assertEquals(2, writes)
                }
                CleanupRetry.REPLACEMENT -> {
                    saved = replacement
                    assertFalse(useCase.restartReviewed(accountKeyId, reviewed, attempt) { true })
                    assertEquals(replacement, saved)
                    assertEquals(1, writes)
                }
                CleanupRetry.WALLET -> {
                    wallet.replaceWallet {}
                    assertFalse(useCase.restartReviewed(accountKeyId, reviewed, attempt) { true })
                    assertEquals(original, saved)
                    assertEquals(1, writes)
                }
                CleanupRetry.SUCCESSOR,
                CleanupRetry.SUCCESSOR_WITH_PREDECESSOR_JOURNAL -> {
                    fakeSdk.addTx(
                        FakeOrchardMigrationSdk.SimTx(
                            id = 2L, isTransfer = true, layer = 0, scheduledHeight = 100L, anchorBoundary = null,
                        )
                    )
                    val hasOldJournal = retry == CleanupRetry.SUCCESSOR_WITH_PREDECESSOR_JOURNAL
                    if (hasOldJournal) {
                        assertFalse(useCase.restartReviewed(accountKeyId, reviewed, attempt) { true })
                    } else {
                        saved = replacement
                    }
                    val nextPlan = checkNotNull(fakeSdk.getMigrationTransferStates()).reviewedRows()
                    val nextAttempt = RestartMigrationUseCase.Attempt()
                    assertTrue(useCase.restartReviewed(accountKeyId, nextPlan, nextAttempt) { true })
                    assertFalse(useCase.restartReviewed(accountKeyId, reviewed, attempt) { true })
                    assertEquals(original.takeIf { hasOldJournal }, saved)
                    assertEquals(if (hasOldJournal) 1 else 2, writes)
                }
            }
            val expectedClears = when (retry) {
                CleanupRetry.SUCCESSOR, CleanupRetry.SUCCESSOR_WITH_PREDECESSOR_JOURNAL -> 2
                else -> 1
            }
            coVerify(exactly = expectedClears) { fakeSdk.clearMigration() }
            verify { scheduler.cancel(accountKeyId) }
            verify { restartSchedule.clearOwner(accountKeyId) }
            verify(exactly = 0) { keystonePczt.clear() }
            verify { notifier.cancel(accountKeyId) }
            verify { notifier.cancelStepDue(accountKeyId) }
            coVerify { liveDriver.stopAndJoin(accountKeyId) }
            verify { transferStateRepository.clear(accountKeyId) }
        }
    }

    private enum class CleanupRetry { SAME, REPLACEMENT, WALLET, SUCCESSOR, SUCCESSOR_WITH_PREDECESSOR_JOURNAL }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `restart drains the last live read and clears the cache after source cancellation`() =
        runTest {
            val selected = account(UUID.fromString("00000000-0000-0000-0000-0000000000a2"))
            val accountKeyId = selected.sdkAccount.accountUuid.toStorageKeyId()
            val fakeSdk = FakeOrchardMigrationSdk()
            val accountDataSource =
                mockk<AccountDataSource> {
                    coEvery { getSelectedAccount() } returns selected
                    every { allAccounts } returns MutableStateFlow(listOf(selected))
                    coEvery { confirmSelection(selected) } returns mockk {
                        every { canOperate() } returns true
                    }
                }
            val liveDriver = mockk<MigrationLiveDriver>(relaxed = true)
            val transferStateRepository = mockk<MigrationTransferStateRepository>(relaxed = true)
            val callOrder = mutableListOf<String>()
            var busy = true
            val drained = CompletableDeferred<Unit>()
            val read = CompletableDeferred<Unit>()
            var permits = true
            coEvery { liveDriver.stopAndJoin(accountKeyId) } coAnswers {
                callOrder.add("stop")
                drained.await()
            }
            every { transferStateRepository.clear(accountKeyId) } answers { callOrder.add("clear") }

            val useCase =
                RestartMigrationUseCase(
                    accountDataSource = accountDataSource,
                    getOrchardMigrationSdk =
                        mockk<GetOrchardMigrationSdkUseCase> {
                            coEvery { fromHydratedAccounts(accountKeyId) } coAnswers {
                                read.await()
                                fakeSdk
                            }
                        },
                    migrationScheduler = mockk(relaxed = true),
                    pendingMigrationTorFailureStorageProvider = mockk(relaxed = true),
                    restartMigrationScheduleRepository = mockk(relaxed = true),
                    pendingKeystoneMigrationPcztsRepository = mockk(relaxed = true),
                    migrationNotifier = mockk(relaxed = true),
                    migrationLiveDriver = liveDriver,
                    migrationTransferStateRepository = transferStateRepository,
                    drive = mockk<MigrationDriveOnce> {
                        every { permitsForeground(accountKeyId) } returns true
                        coEvery { withExclusiveAccess<Boolean>(any(), any()) } coAnswers {
                            if (busy) null else secondArg<suspend () -> Boolean>().invoke()
                        }
                    },
                    pendingSchedule = mockk(relaxed = true),
                    walletWriteAccess = WalletWriteAccess(),
                )

            assertFalse(useCase())
            kotlin.test.assertFailsWith<IllegalStateException> { useCase(accountKeyId) }
            kotlin.test.assertFalse(fakeSdk.clearMigrationCalled)
            kotlin.test.assertEquals(emptyList(), callOrder)

            busy = false
            val beforeRelock = launch {
                kotlin.test.assertFalse(useCase(accountKeyId) { permits })
            }
            runCurrent()
            permits = false
            read.complete(Unit)
            beforeRelock.join()
            kotlin.test.assertFalse(fakeSdk.clearMigrationCalled)
            kotlin.test.assertEquals(emptyList(), callOrder)

            val restarting = launch { useCase() }
            runCurrent()

            kotlin.test.assertEquals(listOf("stop"), callOrder)
            restarting.cancel()
            drained.complete(Unit)
            restarting.join()
            kotlin.test.assertEquals(listOf("stop", "clear"), callOrder)
        }
}
