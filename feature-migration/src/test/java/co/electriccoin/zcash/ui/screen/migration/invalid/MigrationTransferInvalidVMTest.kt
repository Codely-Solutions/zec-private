package co.electriccoin.zcash.ui.screen.migration.invalid

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.common.model.LceError
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.R as DesignR
import cash.z.ecc.android.sdk.AttentionReason
import co.electriccoin.zcash.ui.common.model.migration.MigrationTransferBlocker
import cash.z.ecc.android.sdk.MigrationRestartOutcome
import cash.z.ecc.android.sdk.MigrationSchedule
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.MigrationTransferStates
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.TransferProposal
import cash.z.ecc.android.sdk.fixture.AccountFixture
import co.electriccoin.zcash.ui.BaseNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationOrigin
import co.electriccoin.zcash.ui.NavigationOrigins
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.model.migration.LiveMigrationSnapshot
import co.electriccoin.zcash.ui.common.model.migration.LiveMigrationTransfer
import co.electriccoin.zcash.ui.common.model.migration.MigrationAttentionKind
import co.electriccoin.zcash.ui.common.repository.RestartMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationPrivacyOrReviewDestinationUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationSnapshotUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.screen.migration.setup.MigrationSetupArgs
import co.electriccoin.zcash.work.MigrationDriveOnce
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.util.UUID
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Clock
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationTransferInvalidVMTest {
    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun transfer(index: Int, id: Long, isSent: Boolean, expiryAtEpochSeconds: Long?) =
        LiveMigrationTransfer(
            id = id,
            index = index,
            amountZatoshi = 100_000L,
            scheduledHeight = 1_000L + index,
            scheduledAt = Instant.fromEpochSeconds(0),
            isSent = isSent,
            isProved = true,
            action = null,
            blocker = null,
            expiryAt = expiryAtEpochSeconds?.let { Instant.fromEpochSeconds(it) },
            minedHeight = null,
        )

    private fun snapshot(transfers: List<LiveMigrationTransfer>) =
        LiveMigrationSnapshot(transfers = transfers, preparations = emptyList(), tipHeight = 1_000L)

    private fun expiredPlan() = snapshot(listOf(transfer(0, 11L, isSent = false, expiryAtEpochSeconds = 100L)))

    @Test
    fun expiredPreparationAllowsRecoveryWithoutInventingACrossingNumber() = runTest {
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } returns
                MigrationState.RequiresAttention(AttentionReason.TransferExpired)
        }
        val plan = snapshot(listOf(transfer(0, 10L, false, null))).copy(
            preparations = listOf(
                mockk { every { blocker } returns MigrationTransferBlocker.EXPIRED }
            )
        )
        val vm = vm(plan, mockk { coEvery { this@mockk() } returns sdk })
        val observer = launch { vm.state.collect {} }
        advanceUntilIdle()
        val content = checkNotNull(vm.state.value.content)
        assertEquals(MigrationAttentionKind.PLAN_UPDATE, content.kind)
        assertEquals(null, content.invalidRange)
        assertEquals(1, content.totalCount)
        observer.cancel()
    }

    @Test
    fun noExpiredTransferOrContinueWithoutAnAffectedPlan() = runTest {
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } returns
                MigrationState.RequiresAttention(AttentionReason.InvalidTransfer(99L))
        }
        val lookup = mockk<GetOrchardMigrationSdkUseCase> { coEvery { this@mockk() } returns sdk }
        val missing = mockk<GetOrchardMigrationSdkUseCase> {
            coEvery { this@mockk() } throws IllegalStateException("Unavailable")
        }
        for (vm in listOf(vm(null, lookup), vm(expiredPlan(), lookup), vm(expiredPlan(), missing))) {
            val observer = launch { vm.state.collect {} }
            advanceUntilIdle()
            assertEquals(null, vm.state.value.content)
            checkNotNull(vm.state.value.error)
            observer.cancel()
        }
        coVerify(exactly = 0) { sdk.restartCurrentMigrationStep() }
    }

    @Test
    fun invalidTransferReasonShowsPlanUpdateKindAndTheOneNamedTransfer() =
        runTest {
            val snap =
                snapshot(
                    listOf(
                        transfer(0, 10L, isSent = true, expiryAtEpochSeconds = 100L),
                        transfer(1, 11L, isSent = false, expiryAtEpochSeconds = 200L),
                    )
                )
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { getMigrationState() } returns
                        MigrationState.RequiresAttention(AttentionReason.InvalidTransfer(11L))
                    coEvery { getMigrationStateUnreconciled() } returns
                        MigrationState.RequiresAttention(AttentionReason.InvalidTransfer(11L))
                }
            val vm =
                vm(
                    snapshot = snap,
                    getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
                )
            val collectJob = launch { vm.state.collect {} }
            advanceUntilIdle()

            val content = vm.state.value.content
            assertEquals(MigrationAttentionKind.PLAN_UPDATE, content?.kind)
            assertEquals(StringResource.ByString("2"), content?.invalidRange)
            collectJob.cancel()
        }

    @Test
    fun transferExpiredReasonShowsTransferExpiredKindAndTheRealExpiredRangeNotEveryRemainingTransfer() =
        runTest {
            // t1 is unsent but not yet expired at "now" (the VM compares against the real wall
            // clock) — the old cached-count logic would have wrongly included it (everything after
            // the completed count). Only t2 (already past its expiry) should show up.
            val now = Clock.System.now().epochSeconds
            val snap =
                snapshot(
                    listOf(
                        transfer(0, 10L, isSent = true, expiryAtEpochSeconds = now - 1_000L),
                        transfer(1, 11L, isSent = false, expiryAtEpochSeconds = now + 10_000L),
                        transfer(2, 12L, isSent = false, expiryAtEpochSeconds = now - 100L),
                    )
                )
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { getMigrationState() } returns
                        MigrationState.RequiresAttention(AttentionReason.TransferExpired)
                    coEvery { getMigrationStateUnreconciled() } returns
                        MigrationState.RequiresAttention(AttentionReason.TransferExpired)
                }
            val vm =
                vm(
                    snapshot = snap,
                    getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
                )
            val collectJob = launch { vm.state.collect {} }
            advanceUntilIdle()

            val content = vm.state.value.content
            assertEquals(MigrationAttentionKind.TRANSFER_EXPIRED, content?.kind)
            assertEquals(1, content?.remainingCount)
            assertEquals(StringResource.ByString("3"), content?.invalidRange)
            collectJob.cancel()
        }

    @Test
    fun onContinueStoresRestartedScheduleForReviewToReuseInsteadOfDiscardingIt() =
        runTest {
            val restartedSchedule =
                MigrationSchedule(
                    transfers =
                        listOf(
                            TransferProposal(
                                id = 100L,
                                amountZatoshi = 900_000L,
                                anchorHeight = 0L,
                                nextExecutableAfterHeight = 100L,
                                expiryHeight = 200L,
                            )
                        ),
                    estimatedDurationHours = 1,
                    proposalHandle = 0L,
                )
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { getMigrationState() } returns
                        MigrationState.RequiresAttention(AttentionReason.TransferExpired)
                    coEvery { getMigrationStateUnreconciled() } returns
                        MigrationState.RequiresAttention(AttentionReason.TransferExpired)
                    coEvery { getMigrationTransferStates() } returns livePlan()
                    coEvery { restartCurrentMigrationStep() } returns
                        MigrationRestartOutcome.Replanned(restartedSchedule)
                }
            val restartRepo = mockk<RestartMigrationScheduleRepository>(relaxed = true)
            val router = FakeNavigationRouter()
            val vm =
                vm(
                    snapshot = expiredPlan(),
                    getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
                    restartMigrationScheduleRepository = restartRepo,
                    router = router,
                )
            val collectJob = launch { vm.state.collect {} }
            advanceUntilIdle()

            invokeOnContinue(vm)
            advanceUntilIdle()

            coVerify(exactly = 1) { restartRepo.set(any(), restartedSchedule) }
            assertEquals(1, router.replacedRoutes.size)
            collectJob.cancel()
        }

    private fun livePlan(id: Long = 11L) = MigrationTransferStates(
        transfers = listOf(
            MigrationTransferState(
                id = id, isTransfer = true, isSent = false, isProved = true, scheduledHeight = 1_000L,
                anchorBoundaryHeight = null, amountZatoshi = 100_000L,
            )
        ),
        tipHeight = 1_001L,
    )

    @Test
    fun changedRecoveryWithTheSameReasonCannotReplaceAnotherPlan() = checkChangedRecovery(false)

    @Test
    fun changedRecoveryAfterSyncRetiresTheOldAction() = checkChangedRecovery(true)

    private fun checkChangedRecovery(resolved: Boolean) = runTest {
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } returns
                MigrationState.RequiresAttention(AttentionReason.TransferExpired)
            coEvery { getMigrationTransferStates() } returns livePlan()
            coEvery { restartCurrentMigrationStep() } returns
                MigrationRestartOutcome.CancelledUntilNetworkUpgrade(2_000L)
        }
        val router = FakeNavigationRouter()
        val vm = vm(expiredPlan(), mockk { coEvery { this@mockk() } returns sdk }, router = router)
        val observer = launch { vm.state.collect {} }
        advanceUntilIdle()
        if (resolved) {
            coEvery { sdk.getMigrationStateUnreconciled() } returns MigrationState.NotStarted
        } else {
            coEvery { sdk.getMigrationTransferStates() } returns livePlan(id = 12L)
        }
        val old = checkNotNull(vm.state.value.content)
        old.onContinue()
        advanceUntilIdle()
        coVerify(exactly = 0) { sdk.restartCurrentMigrationStep() }
        kotlin.test.assertNull(vm.state.value.content)
        val sheet = kotlin.test.assertIs<LceError.BottomSheet>(vm.state.value.error).state
        assertEquals(stringRes(DesignR.string.general_back), sheet.primaryAction.text)
        sheet.primaryAction.onClick()
        assertEquals(1, router.backCount)
        observer.cancel()
    }

    @Test
    fun aFailedRouteLookupRetriesWithoutRestartingThePlan() = runTest {
        val schedule = mockk<MigrationSchedule>()
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } returns
                MigrationState.RequiresAttention(AttentionReason.TransferExpired)
            coEvery { getMigrationTransferStates() } returns livePlan()
            coEvery { restartCurrentMigrationStep() } returns MigrationRestartOutcome.Replanned(schedule)
        }
        val repo = mockk<RestartMigrationScheduleRepository>(relaxed = true)
        val router = FakeNavigationRouter()
        val transport = mockk<GetMigrationPrivacyOrReviewDestinationUseCase>()
        io.mockk.every { repo.set(any(), schedule) } returns "replacement"
        coEvery { transport(any(), any(), "replacement") } throws IllegalStateException("Cannot read Tor preference")
        val vm = vm(
            snapshot = expiredPlan(),
            getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
            restartMigrationScheduleRepository = repo,
            router = router,
            transport = transport,
        )
        val observer = launch { vm.state.collect {} }
        advanceUntilIdle()
        invokeOnContinue(vm)
        advanceUntilIdle()
        coVerify(exactly = 1) { repo.set(any(), schedule) }
        assertEquals(0, router.replacedRoutes.size)
        coEvery { sdk.getMigrationStateUnreconciled() } returns MigrationState.NotStarted
        val next = Any()
        coEvery { transport(any(), any(), "replacement") } returns next
        invokeOnContinue(vm)
        advanceUntilIdle()
        coVerify(exactly = 1) { sdk.restartCurrentMigrationStep() }
        coVerify(exactly = 1) { repo.set(any(), schedule) }
        assertEquals(listOf(next), router.replacedRoutes)
        observer.cancel()
    }

    @Test
    fun continuingBeforeNu7CancelsTheRunAndOpensTheSetupScreenWithoutAPlan() =
        runTest {
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { getMigrationState() } returns
                        MigrationState.RequiresAttention(AttentionReason.TransferExpired)
                    coEvery { getMigrationStateUnreconciled() } returns
                        MigrationState.RequiresAttention(AttentionReason.TransferExpired)
                    coEvery { getMigrationTransferStates() } returns livePlan()
                    coEvery { restartCurrentMigrationStep() } returns
                        MigrationRestartOutcome.CancelledUntilNetworkUpgrade(2_000L)
                }
            val restartRepo = mockk<RestartMigrationScheduleRepository>(relaxed = true)
            val router = FakeNavigationRouter()
            val vm =
                vm(
                    snapshot = expiredPlan(),
                    getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
                    restartMigrationScheduleRepository = restartRepo,
                    router = router,
                )
            val collectJob = launch { vm.state.collect {} }
            advanceUntilIdle()

            invokeOnContinue(vm)
            advanceUntilIdle()

            coVerify(exactly = 0) { restartRepo.set(any(), any()) }
            assertEquals(listOf<Any>(MigrationSetupArgs), router.replacedRoutes.toList())
            collectJob.cancel()
        }

    @Test
    fun temporaryAccountCheckFailureOffersRetryBeforeRestart() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } returns
                MigrationState.RequiresAttention(AttentionReason.TransferExpired)
            coEvery { getMigrationTransferStates() } returns livePlan()
            coEvery { restartCurrentMigrationStep() } returns MigrationRestartOutcome.Replanned(mockk())
        }
        var verified = false
        val vm = vm(
            snapshot = expiredPlan(),
            getOrchardMigrationSdk = mockk { coEvery { this@mockk() } returns sdk },
            committed = { verified },
        )
        val observer = launch { vm.state.collect {} }
        advanceUntilIdle()
        invokeOnContinue(vm)
        advanceUntilIdle()
        coVerify(exactly = 0) { sdk.restartCurrentMigrationStep() }
        val sheet = kotlin.test.assertIs<LceError.BottomSheet>(vm.state.value.error).state
        assertEquals(stringRes(DesignR.string.disconnectHWWallet_tryAgain), sheet.primaryAction.text)
        verified = true
        sheet.primaryAction.onClick()
        advanceUntilIdle()
        coVerify(exactly = 1) { sdk.restartCurrentMigrationStep() }
        observer.cancel()
    }

    private fun invokeOnContinue(vm: MigrationTransferInvalidVM) {
        checkNotNull(vm.state.value.content).onContinue()
    }

    @Test
    fun backDuringRouteLookupKeepsThePreviousScreen() = runTest {
        val gate = CompletableDeferred<Unit>()
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } returns
                MigrationState.RequiresAttention(AttentionReason.TransferExpired)
            coEvery { getMigrationTransferStates() } returns livePlan()
            coEvery { restartCurrentMigrationStep() } returns MigrationRestartOutcome.Replanned(mockk())
        }
        val transport = mockk<GetMigrationPrivacyOrReviewDestinationUseCase> {
            coEvery { this@mockk(any(), any(), any()) } coAnswers {
                gate.await()
                Any()
            }
        }
        val router = FakeNavigationRouter()
        val vm = vm(
            expiredPlan(),
            mockk { coEvery { this@mockk() } returns sdk },
            router = router,
            transport = transport,
        )
        val observer = launch { vm.state.collect {} }
        runCurrent()
        val screen = checkNotNull(vm.state.value.content)
        screen.onContinue()
        runCurrent()
        coVerify(exactly = 1) { transport(any(), any(), any()) }
        screen.onBack()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, router.backCount)
        assertEquals(emptyList(), router.replacedRoutes)
        observer.cancel()
    }

    @Test
    fun secondTapKeepsTheOriginalReplanAndRoute() = runTest {
        val finish = CompletableDeferred<Unit>()
        var replaced = false
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } coAnswers {
                if (replaced) MigrationState.NotStarted
                else MigrationState.RequiresAttention(AttentionReason.TransferExpired)
            }
            coEvery { getMigrationTransferStates() } returns livePlan()
            coEvery { restartCurrentMigrationStep() } coAnswers {
                finish.await()
                replaced = true
                MigrationRestartOutcome.Replanned(mockk<MigrationSchedule>())
            }
        }
        val destination = Any()
        val transport = mockk<GetMigrationPrivacyOrReviewDestinationUseCase> {
            coEvery { this@mockk(any(), any(), any()) } coAnswers {
                kotlinx.coroutines.yield()
                destination
            }
        }
        val router = FakeNavigationRouter()
        val vm = vm(
            expiredPlan(),
            mockk { coEvery { this@mockk() } returns sdk },
            router = router,
            transport = transport,
        )
        val observer = launch { vm.state.collect {} }
        runCurrent()
        val button = checkNotNull(vm.state.value.content).onContinue
        button()
        runCurrent()
        kotlin.test.assertTrue(vm.state.value.isLoading)
        coVerify(exactly = 1) { sdk.restartCurrentMigrationStep() }
        button()
        runCurrent()
        finish.complete(Unit)
        advanceUntilIdle()
        coVerify(exactly = 1) { sdk.restartCurrentMigrationStep() }
        assertEquals(listOf(destination), router.replacedRoutes)
        observer.cancel()
    }

    @Test
    fun resetDrainsAnAdmittedReplanAndSuppressesItsLateNavigation() = runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } returns
                MigrationState.RequiresAttention(AttentionReason.TransferExpired)
            coEvery { getMigrationTransferStates() } returns livePlan()
            coEvery { restartCurrentMigrationStep() } coAnswers {
                started.complete(Unit)
                finish.await()
                MigrationRestartOutcome.Replanned(mockk<MigrationSchedule>())
            }
        }
        val writes = WalletWriteAccess()
        val restartRepo = mockk<RestartMigrationScheduleRepository>(relaxed = true)
        val router = FakeNavigationRouter()
        val vm = vm(expiredPlan(), mockk { coEvery { this@mockk() } returns sdk }, restartRepo, router, writes)
        val collector = launch { vm.state.collect {} }
        runCurrent()
        invokeOnContinue(vm)
        started.await()

        val reset = launch { writes.beginReset() }
        runCurrent()
        assertFalse(reset.isCompleted)
        finish.complete(Unit)
        reset.join()
        runCurrent()

        coVerify(exactly = 1) { sdk.restartCurrentMigrationStep() }
        coVerify(exactly = 0) { restartRepo.set(any(), any()) }
        assertEquals(emptyList(), router.replacedRoutes)
        assertEquals(null, vm.state.value.content)
        checkNotNull(vm.state.value.error)
        collector.cancel()
    }

    private fun vm(
        snapshot: LiveMigrationSnapshot?,
        getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
        restartMigrationScheduleRepository: RestartMigrationScheduleRepository = mockk(relaxed = true),
        router: NavigationRouter = FakeNavigationRouter(),
        walletWrites: WalletWriteAccess = WalletWriteAccess(),
        transport: GetMigrationPrivacyOrReviewDestinationUseCase = mockk(relaxed = true),
        committed: () -> Boolean = { true },
    ): MigrationTransferInvalidVM {
        val fakeAccount =
            AccountFixture.new(
                accountUuid = UUID.fromString("00000000-0000-0000-0000-000000000001")
            )
        val walletAccount: WalletAccount =
            mockk(relaxed = true) {
                every { sdkAccount } returns fakeAccount
                every { isSelected } returns true
            }
        val owner = fakeAccount.accountUuid.toStorageKeyId()
        val accountDataSource = mockk<AccountDataSource> {
            every { allAccounts } returns MutableStateFlow(listOf(walletAccount))
            every { selectionRevision } returns 0L
            every { selectionChecks } returns kotlinx.coroutines.flow.flowOf(Unit)
            coEvery { isCommittedSelection(walletAccount) } coAnswers { committed() }
        }
        val sdkLookup = mockk<GetOrchardMigrationSdkUseCase> {
            coEvery { this@mockk(owner) } coAnswers { getOrchardMigrationSdk() }
            coEvery { fromHydratedAccounts(owner) } coAnswers { getOrchardMigrationSdk() }
        }
        val drive = mockk<MigrationDriveOnce>(relaxed = true) {
            coEvery { withIdleDrive<MigrationRestartOutcome?>(any()) } coAnswers {
                firstArg<suspend () -> MigrationRestartOutcome?>()()
            }
        }
        return MigrationTransferInvalidVM(
            entryId = "recovery",
            chooseTransport = transport,
            getOrchardMigrationSdk = sdkLookup,
            writes = MigrationWalletWrites(accountDataSource, sdkLookup, walletWrites, drive),
            getMigrationSnapshot =
                mockk<GetMigrationSnapshotUseCase> {
                    coEvery { this@mockk(owner) } returns snapshot
                },
            restartMigrationScheduleRepository = restartMigrationScheduleRepository,
            navigationRouter = router,
            errorStateMapper = ErrorMapperUseCase(mockk(), mockk()),
        )
    }

    private class FakeNavigationRouter : NavigationRouter {
        val replacedRoutes = mutableListOf<Any>()

        override fun forward(vararg routes: Any) = Unit

        override fun replace(vararg routes: Any) {
            replacedRoutes.addAll(routes)
        }

        override fun replaceAll(vararg routes: Any) = Unit

        override fun replaceFrom(route: KClass<*>, vararg routes: Any) = Unit

        var backCount = 0
        override fun back() {
            backCount++
        }

        override fun backTo(route: KClass<*>) = Unit

        override val origins = mockk<NavigationOrigins> {
            every { captureVisit("recovery") } answers { NavigationOrigin("recovery") { backCount == 0 } }
        }

        override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) {
            val entry = mockk<NavBackStackEntry> { every { id } returns "recovery" }
            val pending = block(entry) as? NavigationCommand.FromEntry ?: return
            when (val command = pending.resolve(entry)) {
                NavigationCommand.Back -> back()
                is NavigationCommand.Replace -> replacedRoutes.addAll(command.routes)
                else -> error("Unexpected command")
            }
        }

        override fun backToRoot() = Unit

        override fun observePipeline(): Flow<BaseNavigationCommand> = emptyFlow()
    }
}
