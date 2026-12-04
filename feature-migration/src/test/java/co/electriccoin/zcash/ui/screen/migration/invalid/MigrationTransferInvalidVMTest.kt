package co.electriccoin.zcash.ui.screen.migration.invalid

import androidx.lifecycle.viewModelScope
import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.AttentionReason
import cash.z.ecc.android.sdk.MigrationRestartOutcome
import cash.z.ecc.android.sdk.MigrationSchedule
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.TransferProposal
import cash.z.ecc.android.sdk.fixture.AccountFixture
import co.electriccoin.zcash.ui.BaseNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.LceContent
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.migration.LiveMigrationSnapshot
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.common.model.migration.LiveMigrationTransfer
import co.electriccoin.zcash.ui.common.model.migration.MigrationAttentionKind
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.AutomaticServerRepository
import co.electriccoin.zcash.ui.common.repository.RestartMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.repository.RestartMigrationScheduleRepositoryImpl
import co.electriccoin.zcash.ui.common.usecase.GetMigrationPrivacyOrReviewDestinationUseCase
import co.electriccoin.zcash.ui.screen.migration.customservertor.MigrationCustomServerTorArgs
import co.electriccoin.zcash.ui.screen.migration.privacy.MigrationPrivacyArgs
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationSnapshotUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.usecase.MigrationPlanReview
import co.electriccoin.zcash.ui.common.usecase.MigrationReplanAccess
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.screen.migration.setup.MigrationSetupArgs
import co.electriccoin.zcash.work.MigrationDriveOnce
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.io.IOException
import java.util.UUID
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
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
                    getOrchardMigrationSdk = migrationSdk(sdk),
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
                    getOrchardMigrationSdk = migrationSdk(sdk),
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
            val entered = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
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
                    coEvery { restartCurrentMigrationStep() } coAnswers {
                        entered.complete(Unit)
                        finish.await()
                        MigrationRestartOutcome.Replanned(restartedSchedule)
                    }
                }
            val restartRepo = RestartMigrationScheduleRepositoryImpl()
            val router = FakeNavigationRouter()
            var custom = true
            val vm =
                vm(
                    snapshot = snapshot(emptyList()),
                    getOrchardMigrationSdk = migrationSdk(sdk),
                    restartMigrationScheduleRepository = restartRepo,
                    router = router,
                    isCustomServer = { custom },
                )
            val collectJob = launch { vm.state.collect {} }
            advanceUntilIdle()

            requireNotNull(vm.state.value.content).onContinue()
            entered.await()
            requireNotNull(vm.state.value.content).onContinue()
            advanceUntilIdle()
            finish.complete(Unit)
            advanceUntilIdle()

            val warning = router.forwardedRoutes.single() as MigrationCustomServerTorArgs
            val recoveryId = requireNotNull(warning.recoveryId)
            assertEquals(restartedSchedule, restartRepo.find(warning.accountKeyId, recoveryId)?.schedule)
            assertEquals(emptyList(), router.replacedRoutes)

            custom = false
            requireNotNull(vm.state.value.content).onContinue()
            advanceUntilIdle()

            assertEquals(
                MigrationPrivacyArgs(MigrationMode.AUTOMATIC, warning.accountKeyId, recoveryId),
                router.forwardedRoutes.last(),
            )
            coVerify(exactly = 1) { sdk.restartCurrentMigrationStep() }
            collectJob.cancel()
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
                    coEvery { restartCurrentMigrationStep() } returns
                        MigrationRestartOutcome.CancelledUntilNetworkUpgrade(2_000L)
                }
            val restartRepo = mockk<RestartMigrationScheduleRepository>(relaxed = true) {
                every { find(any(), any()) } returns null
            }
            val router = FakeNavigationRouter()
            val vm =
                vm(
                    snapshot = snapshot(emptyList()),
                    getOrchardMigrationSdk = migrationSdk(sdk),
                    restartMigrationScheduleRepository = restartRepo,
                    router = router,
                )
            val collectJob = launch { vm.state.collect {} }
            advanceUntilIdle()

            requireNotNull(vm.state.value.content).onContinue()
            advanceUntilIdle()

            coVerify(exactly = 0) { restartRepo.set(any(), any(), any()) }
            assertEquals(listOf<Any>(MigrationSetupArgs()), router.replacedRoutes.toList())
            collectJob.cancel()
        }

    @Test
    fun restoredRecoveryForDifferentAccountNeverLoadsTheSelectedAccountsPlan() = runTest {
        val getSdk = mockk<GetOrchardMigrationSdkUseCase>()
        val vm = vm(
            snapshot = null,
            getOrchardMigrationSdk = getSdk,
            args = MigrationTransferInvalidArgs("00000000000000000000000000000002"),
        )
        val collection = launch { vm.state.collect {} }
        advanceUntilIdle()

        assertNull(vm.state.value.content)
        coVerify(exactly = 0) { getSdk(any()) }
        collection.cancel()
    }

    @Test
    fun staleAttentionDoesNotRestartMigrationFromAnOldButton() = runTest {
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } returnsMany listOf(
                MigrationState.RequiresAttention(AttentionReason.TransferExpired),
                MigrationState.RequiresAttention(AttentionReason.InvalidTransfer(7)),
            )
        }
        val router = FakeNavigationRouter()
        val vm = vm(
            snapshot = null,
            getOrchardMigrationSdk = migrationSdk(sdk),
            router = router,
        )
        val collection = launch { vm.state.collect {} }
        advanceUntilIdle()

        requireNotNull(vm.state.value.content).onContinue()
        advanceUntilIdle()

        assertEquals(MigrationAttentionKind.PLAN_UPDATE, vm.state.value.content?.kind)
        assertEquals(emptyList(), router.replacedRoutes)
        coVerify(exactly = 0) { sdk.restartCurrentMigrationStep() }
        collection.cancel()
    }

    @Test
    fun anotherExpiredTransferRequiresReviewBeforeRestart() = runTest {
        val state = MigrationState.RequiresAttention(AttentionReason.TransferExpired)
        val sdk = mockk<OrchardMigrationSdk> { coEvery { getMigrationStateUnreconciled() } returns state }
        val now = Clock.System.now().epochSeconds
        val first = transfer(0, 10L, isSent = false, expiryAtEpochSeconds = now - 10L)
        val later = transfer(1, 11L, isSent = false, expiryAtEpochSeconds = now + 100L)
        var live = snapshot(listOf(first, later))
        val vm = vm(live, migrationSdk(sdk), readSnapshot = { live })
        val collection = launch { vm.state.collect {} }
        advanceUntilIdle()

        val displayed = requireNotNull(vm.state.value.content)
        assertEquals(1, displayed.remainingCount)
        live = snapshot(listOf(first, later.copy(expiryAt = Instant.fromEpochSeconds(now - 1L))))
        displayed.onContinue()
        advanceUntilIdle()

        coVerify(exactly = 0) { sdk.restartCurrentMigrationStep() }
        assertEquals(2, vm.state.value.content?.remainingCount)
        collection.cancel()
    }

    @Test
    fun replacementReturningAfterDisposalCannotPublishAnUnreachableProposal() = runTest {
        val state = MigrationState.RequiresAttention(AttentionReason.TransferExpired)
        val entered = CompletableDeferred<Unit>()
        val result = CompletableDeferred<MigrationRestartOutcome>()
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } returns state
            coEvery { restartCurrentMigrationStep() } coAnswers {
                entered.complete(Unit)
                result.await()
            }
        }
        val repo = mockk<RestartMigrationScheduleRepository>(relaxUnitFun = true) {
            every { find(any(), any()) } returns null
        }
        val vm = vm(snapshot(emptyList()), migrationSdk(sdk), restartMigrationScheduleRepository = repo)
        val collection = launch { vm.state.collect {} }
        advanceUntilIdle()
        requireNotNull(vm.state.value.content).onContinue()
        entered.await()

        vm.viewModelScope.cancel()
        MigrationTransferInvalidVM::class.java.getDeclaredMethod("onCleared")
            .apply { isAccessible = true }
            .invoke(vm)
        result.complete(MigrationRestartOutcome.Replanned(MigrationSchedule(emptyList(), 0, 1L)))
        advanceUntilIdle()

        coVerify(exactly = 0) { repo.set(any(), any(), any()) }
        collection.cancel()
    }

    @Test
    fun aReplanCannotBeHandedToANewWalletGenerationWithTheSameAccountId() = runTest {
        val entered = CompletableDeferred<Unit>()
        val result = CompletableDeferred<MigrationRestartOutcome>()
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } returns
                MigrationState.RequiresAttention(AttentionReason.TransferExpired)
            coEvery { restartCurrentMigrationStep() } coAnswers {
                entered.complete(Unit)
                result.await()
            }
        }
        val repository = mockk<RestartMigrationScheduleRepository>(relaxUnitFun = true) {
            every { find(any(), any()) } returns null
        }
        val walletWriteAccess = WalletWriteAccess()
        val router = FakeNavigationRouter()
        val vm = vm(
            snapshot(emptyList()), migrationSdk(sdk), repository, router, walletWriteAccess = walletWriteAccess,
        )
        val collection = launch { vm.state.collect {} }
        advanceUntilIdle()
        requireNotNull(vm.state.value.content).onContinue()
        entered.await()

        walletWriteAccess.replaceWallet {}
        result.complete(MigrationRestartOutcome.Replanned(MigrationSchedule(emptyList(), 0, 1L)))
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.set(any(), any(), any()) }
        assertEquals(emptyList(), router.forwardedRoutes)
        collection.cancel()
    }

    @Test
    fun retryClearsTheOldJournalAndKeepsTheScheduleReturnedByTheSdk() = runTest {
        val schedule = MigrationSchedule(emptyList(), 0, 1L)
        var state: MigrationState = MigrationState.RequiresAttention(AttentionReason.TransferExpired)
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } answers { state }
            coEvery { restartCurrentMigrationStep() } coAnswers {
                state = mockk<MigrationState.InProgress>()
                MigrationRestartOutcome.Replanned(schedule)
            }
        }
        val repo = RestartMigrationScheduleRepositoryImpl()
        val router = FakeNavigationRouter()
        var retireCalls = 0
        var retry: (() -> Unit)? = null
        val drive = Mutex()
        val vm = vm(
            snapshot(emptyList()), migrationSdk(sdk), repo, router,
            recordRetirement = {
                if (++retireCalls == 1) throw IOException("Synthetic journal clear failure")
            },
            onError = { retry = it.restart },
            drive = drive,
        )
        val collection = launch { vm.state.collect {} }
        advanceUntilIdle()
        requireNotNull(vm.state.value.content).onContinue()
        advanceUntilIdle()

        assertEquals(emptyList(), router.forwardedRoutes)
        drive.lock()
        requireNotNull(retry).invoke()
        advanceUntilIdle()
        assertEquals(1, retireCalls)
        assertEquals(emptyList(), router.forwardedRoutes)
        drive.unlock()
        advanceUntilIdle()

        val privacy = router.forwardedRoutes.single() as MigrationPrivacyArgs
        assertEquals(schedule, repo.find(privacy.accountKeyId, requireNotNull(privacy.recoveryId))?.schedule)
        assertEquals(2, retireCalls)
        coVerify(exactly = 1) { sdk.restartCurrentMigrationStep() }
        collection.cancel()
    }

    @Test
    fun aSyncWaitHasNoRestartActionAndCanBeRefreshed() = runTest {
        var reason: AttentionReason = AttentionReason.SyncRequiredBeforeNext
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } answers { MigrationState.RequiresAttention(reason) }
        }
        val vm = vm(snapshot(emptyList()), migrationSdk(sdk))
        val collection = launch { vm.state.collect {} }
        advanceUntilIdle()

        assertNull(vm.state.value.content)
        coVerify(exactly = 0) { sdk.restartCurrentMigrationStep() }

        reason = AttentionReason.TransferExpired
        vm.load()
        advanceUntilIdle()
        assertEquals(MigrationAttentionKind.TRANSFER_EXPIRED, vm.state.value.content?.kind)
        collection.cancel()
    }

    @Test
    fun restoredRecoveryCanOpenFreshSetupForTheVerifiedRetiredPlanOwner() = runTest {
        val owner = "00000000000000000000000000000001"
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.ReadyToPropose
        }
        val router = FakeNavigationRouter()
        val replanAccess = mockk<MigrationReplanAccess> {
            coEvery { capture(owner) } returnsMany listOf(null, { true }, { true })
        }
        var retired = 0
        var retry: (() -> Unit)? = null
        val vm = vm(
            null,
            migrationSdk(sdk),
            router = router,
            replanAccess = replanAccess,
            recordRetirement = {
                if (++retired == 1) throw IOException("Synthetic journal clear failure")
            },
            onError = { retry = it.restart },
        )
        val collection = launch { vm.state.collect {} }
        advanceUntilIdle()
        assertEquals(emptyList(), router.replacedRoutes)
        assertEquals(0, retired)

        vm.load()
        advanceUntilIdle()

        assertEquals(emptyList(), router.replacedRoutes)
        assertEquals(1, retired)
        requireNotNull(retry).invoke()
        advanceUntilIdle()

        assertEquals(MigrationSetupArgs(owner), router.replacedRoutes.single() as MigrationSetupArgs)
        assertEquals(2, retired)
        coVerify(exactly = 0) { sdk.restartCurrentMigrationStep() }
        collection.cancel()
    }

    private fun vm(
        snapshot: LiveMigrationSnapshot?,
        getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
        restartMigrationScheduleRepository: RestartMigrationScheduleRepository =
            RestartMigrationScheduleRepositoryImpl(),
        router: NavigationRouter = FakeNavigationRouter(),
        args: MigrationTransferInvalidArgs = MigrationTransferInvalidArgs("00000000000000000000000000000001"),
        isCustomServer: () -> Boolean = { false },
        readSnapshot: () -> LiveMigrationSnapshot? = { snapshot },
        walletWriteAccess: WalletWriteAccess = WalletWriteAccess(),
        recordRetirement: suspend () -> Unit = {},
        onError: (LceContent.Error) -> Unit = {},
        drive: Mutex = Mutex(),
        replanAccess: MigrationReplanAccess = mockk<MigrationReplanAccess> {
            coEvery { this@mockk.capture(any()) } returns null
        },
    ): MigrationTransferInvalidVM {
        val fakeAccount =
            AccountFixture.new(
                accountUuid = UUID.fromString("00000000-0000-0000-0000-000000000001")
            )
        val walletAccount: WalletAccount =
            mockk(relaxed = true) {
                every { sdkAccount } returns fakeAccount
            }
        val getSelectedWalletAccount =
            mockk<GetSelectedWalletAccountUseCase> {
                coEvery { this@mockk() } returns walletAccount
                every { current() } returns walletAccount
            }
        return MigrationTransferInvalidVM(
            args = args,
            migrationDriveOnce = mockk {
                every { permitsForeground(args.accountKeyId) } returns true
                coEvery { recordRetiredPlan(args.accountKeyId, requireDurableClear = true) } coAnswers {
                    recordRetirement()
                }
                coEvery { withIdleDrive<Any?>(any()) } coAnswers {
                    drive.withLock { firstArg<suspend () -> Any?>().invoke() }
                }
                coEvery { withExclusiveAccess<MigrationRestartOutcome?>(args.accountKeyId, any()) } coAnswers {
                    if (drive.tryLock()) {
                        try {
                            secondArg<suspend () -> MigrationRestartOutcome?>().invoke()
                        } finally {
                            drive.unlock()
                        }
                    } else {
                        null
                    }
                }
            },
            getOrchardMigrationSdk = getOrchardMigrationSdk,
            getSelectedWalletAccount = getSelectedWalletAccount,
            getMigrationSnapshot =
                mockk<GetMigrationSnapshotUseCase> {
                    coEvery { review(any<OrchardMigrationSdk>()) } answers {
                        readSnapshot()?.let { MigrationPlanReview(it, emptyList()) }
                    }
                },
            restartMigrationScheduleRepository = restartMigrationScheduleRepository,
            chooseTransport = GetMigrationPrivacyOrReviewDestinationUseCase(
                getSelectedWalletAccount,
                mockk<IsTorEnabledStorageProvider> { coEvery { get() } returns false },
                mockk<AutomaticServerRepository> { coEvery { isServerCustom() } answers { isCustomServer() } }
            ),
            navigationRouter = router,
            errorStateMapper = mockk<ErrorMapperUseCase>(relaxed = true) {
                every { mapToState(any()) } answers {
                    onError(firstArg())
                    mockk(relaxed = true)
                }
            },
            appAccess = mockk<AppAccessSession> { every { captureCurrentGrant() } returns { true } },
            walletWriteAccess = walletWriteAccess,
            replanAccess = replanAccess,
        )
    }

    private class FakeNavigationRouter : NavigationRouter {
        val replacedRoutes = mutableListOf<Any>()
        val forwardedRoutes = mutableListOf<Any>()

        override fun forward(vararg routes: Any) {
            forwardedRoutes.addAll(routes)
        }

        override fun replace(vararg routes: Any) {
            replacedRoutes.addAll(routes)
        }

        override fun replaceAll(vararg routes: Any) = Unit

        override fun replaceFrom(route: KClass<*>, vararg routes: Any) = Unit

        override fun back() = Unit

        override fun backTo(route: KClass<*>) = Unit

        override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) = Unit

        override fun backToRoot() = Unit

        override fun observePipeline(): Flow<BaseNavigationCommand> = emptyFlow()
    }
}

private fun migrationSdk(sdk: OrchardMigrationSdk): GetOrchardMigrationSdkUseCase = mockk {
    coEvery { this@mockk(any()) } returns sdk
    coEvery { fromHydratedAccounts(any()) } returns sdk
}
