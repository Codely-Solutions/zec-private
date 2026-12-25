package co.electriccoin.zcash.ui.screen.migration.complete

import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.MigrationSummary
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.BaseNavigationCommand
import co.electriccoin.zcash.ui.screen.migration.privacy.MigrationPrivacyArgs
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.common.usecase.GetMigrationPrivacyOrReviewDestinationUseCase
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.migration.MIGRATION_DUST_THRESHOLD_ZATOSHI
import co.electriccoin.zcash.ui.common.model.migration.MIGRATION_RESIDUAL_MIN_ZATOSHI
import co.electriccoin.zcash.ui.common.model.migration.formatMigrationDuration
import co.electriccoin.zcash.ui.common.provider.HasLockedOrchardDustStorageProvider
import co.electriccoin.zcash.ui.common.provider.HasSeenMigrationCompleteStorageProvider
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetIronwoodBalanceUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardBalanceUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.migrationMessageFor
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.work.MigrationScheduler
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationCompleteVMTest {
    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun keystoneAccountWithMigratableResidualBalanceClearsPlanInsteadOfMarkingSeen() =
        runTest {
            // A residual at or above MIGRATION_RESIDUAL_MIN_ZATOSHI is genuinely migratable -- the
            // engine can propose another round for it, so onDone() must clear the plan (not mark
            // seen) and let the home banner re-offer that round.
            val seen = mockk<HasSeenMigrationCompleteStorageProvider>(relaxed = true)
            val router = FakeNavigationRouter()
            val vm =
                vm(
                    seen = seen,
                    account = mockk<KeystoneAccount>(relaxed = true) { every { isSpendable } returns true },
                    orchardBalanceZatoshi = MIGRATION_RESIDUAL_MIN_ZATOSHI + 500_000L,
                    router = router,
                )

            vm.state.value // force lazy init to run (StateFlow combine below reads loadLce)
            advanceUntilIdle()
            invokeOnDone(vm)
            advanceUntilIdle()

            coVerify(exactly = 0) { seen.markSeen("migration-account") }
            assertEquals(1, router.backToRootCount)
        }

    @Test
    fun keystoneAccountWithResidualExactlyAtResidualMinClearsPlanInsteadOfMarkingSeen() =
        runTest {
            // Boundary check: exactly-at-residual-min is still migratable (comparison is `>=`).
            val seen = mockk<HasSeenMigrationCompleteStorageProvider>(relaxed = true)
            val router = FakeNavigationRouter()
            val vm =
                vm(
                    seen = seen,
                    account = mockk<KeystoneAccount>(relaxed = true) { every { isSpendable } returns true },
                    orchardBalanceZatoshi = MIGRATION_RESIDUAL_MIN_ZATOSHI,
                    router = router,
                )

            advanceUntilIdle()
            invokeOnDone(vm)
            advanceUntilIdle()

            coVerify(exactly = 0) { seen.markSeen("migration-account") }
            assertEquals(1, router.backToRootCount)
        }

    @Test
    fun keystoneAccountWithZeroResidualBalanceMarksSeenInsteadOfClearing() =
        runTest {
            val seen = mockk<HasSeenMigrationCompleteStorageProvider>(relaxed = true)
            val router = FakeNavigationRouter()
            val vm =
                vm(
                    seen = seen,
                    account = mockk<KeystoneAccount>(relaxed = true) { every { isSpendable } returns true },
                    orchardBalanceZatoshi = 0L,
                    router = router,
                )

            advanceUntilIdle()
            invokeOnDone(vm)
            advanceUntilIdle()

            coVerify(exactly = 1) { seen.markSeen("migration-account") }
            assertEquals(1, router.backToRootCount)
        }

    @Test
    fun nonKeystoneAccountWithResidualBalanceMarksSeenInsteadOfClearing() =
        runTest {
            // Scope: hot-wallet multi-round continuation is deferred, so a non-Keystone account always
            // takes the terminal path regardless of residual balance.
            val seen = mockk<HasSeenMigrationCompleteStorageProvider>(relaxed = true)
            val router = FakeNavigationRouter()
            val vm =
                vm(
                    seen = seen,
                    account = mockk<ZodlAccount>(relaxed = true) { every { isSpendable } returns true },
                    orchardBalanceZatoshi = 500_000L,
                    router = router,
                )

            advanceUntilIdle()
            invokeOnDone(vm)
            advanceUntilIdle()

            coVerify(exactly = 1) { seen.markSeen("migration-account") }
            assertEquals(1, router.backToRootCount)
        }

    @Test
    fun keystoneAccountWithDustResidualBelowThresholdMarksSeenInsteadOfClearing() =
        runTest {
            // Pins the fix for Task 3's bug: a bare `> 0L` check used to treat *any* nonzero residual
            // as "more rounds needed", incorrectly clearing the plan even for a genuinely-dust residual
            // well below the real completion threshold.
            val seen = mockk<HasSeenMigrationCompleteStorageProvider>(relaxed = true)
            val router = FakeNavigationRouter()
            val vm =
                vm(
                    seen = seen,
                    account = mockk<KeystoneAccount>(relaxed = true) { every { isSpendable } returns true },
                    orchardBalanceZatoshi = MIGRATION_DUST_THRESHOLD_ZATOSHI - 1L,
                    router = router,
                )

            advanceUntilIdle()
            invokeOnDone(vm)
            advanceUntilIdle()

            coVerify(exactly = 1) { seen.markSeen("migration-account") }
            assertEquals(1, router.backToRootCount)
        }

    @Test
    fun keystoneAccountWithResidualExactlyAtThresholdMarksSeenInsteadOfClearing() =
        runTest {
            // Boundary check: exactly-at-threshold is still "done" (comparison is strictly `>`).
            val seen = mockk<HasSeenMigrationCompleteStorageProvider>(relaxed = true)
            val router = FakeNavigationRouter()
            val vm =
                vm(
                    seen = seen,
                    account = mockk<KeystoneAccount>(relaxed = true) { every { isSpendable } returns true },
                    orchardBalanceZatoshi = MIGRATION_DUST_THRESHOLD_ZATOSHI,
                    router = router,
                )

            advanceUntilIdle()
            invokeOnDone(vm)
            advanceUntilIdle()

            coVerify(exactly = 1) { seen.markSeen("migration-account") }
            assertEquals(1, router.backToRootCount)
        }

    @Test
    fun onDoneAgreesWithHomeBannerForResidualInTheDustToResidualMinGap() =
        runTest {
            // Regression guard for the threshold discrepancy this test used to reproduce: onDone()'s
            // `moreRoundsNeeded` check used to compare the residual only against
            // MIGRATION_DUST_THRESHOLD_ZATOSHI (0.0001 ZEC) instead of MIGRATION_RESIDUAL_MIN_ZATOSHI
            // (0.01 ZEC) -- the actual engine minimum below which proposeMigrationTransfers() returns
            // NothingToMigrate. For a balance in the gap between the two (e.g. the live-observed
            // 0.005 ZEC / 500_000L zatoshi used by GetHomeMessageUseCaseMigrationTest's own
            // residue-band tests), that made onDone() and the home banner disagree for identical
            // input: onDone() left "seen complete" unset (expecting another round), while the home
            // banner correctly routed to the residue/lock flow for a balance the engine can never
            // actually turn into another round. Both decisions must now agree: this balance marks
            // the completion seen AND the home banner reports it complete.
            val residualInGapZatoshi = 500_000L
            check(residualInGapZatoshi > MIGRATION_DUST_THRESHOLD_ZATOSHI)
            check(residualInGapZatoshi < MIGRATION_RESIDUAL_MIN_ZATOSHI)

            val seen = mockk<HasSeenMigrationCompleteStorageProvider>(relaxed = true)
            val router = FakeNavigationRouter()
            val vm =
                vm(
                    seen = seen,
                    account = mockk<KeystoneAccount>(relaxed = true) { every { isSpendable } returns true },
                    orchardBalanceZatoshi = residualInGapZatoshi,
                    router = router,
                )

            advanceUntilIdle()
            invokeOnDone(vm)
            advanceUntilIdle()

            coVerify(exactly = 1) { seen.markSeen("migration-account") }

            val homeMessage =
                migrationMessageFor(
                    sdkState = MigrationState.Complete,
                    snapshot = null,
                    hasSeenComplete = false,
                    orchardBalanceZatoshi = residualInGapZatoshi,
                )
            assertEquals(true, homeMessage?.isComplete)
        }

    @Test
    fun remainingBalanceUsesTheAccountBoundReviewForSoftwareAndKeystone() = runTest {
        val software = mockk<ZodlAccount> { every { isSpendable } returns true }
        val hardware = mockk<KeystoneAccount> { every { isSpendable } returns true }
        for (account in listOf<WalletAccount>(software, hardware)) {
            val router = FakeNavigationRouter()
            val route = MigrationPrivacyArgs(MigrationMode.IMMEDIATE, "migration-account")
            var permitted = true
            val destination = mockk<GetMigrationPrivacyOrReviewDestinationUseCase> {
                coEvery { this@mockk(route.mode, route.accountKeyId) } returns route
            }
            val vm = vm(
                account = account,
                router = router,
                args = MigrationCompleteArgs(isResidueOnly = true),
                orchardBalanceZatoshi = 500_000L,
                destination = destination,
                permit = { permitted },
            )
            val collection = launch { vm.state.collect {} }
            advanceUntilIdle()
            val review = assertNotNull(vm.state.value.content).onReviewRemainder
            review()
            advanceUntilIdle()
            assertEquals(listOf<Any>(route), router.forwardedRoutes)
            coEvery { destination(route.mode, route.accountKeyId) } coAnswers {
                permitted = false
                route
            }
            review()
            advanceUntilIdle()
            assertEquals(listOf<Any>(route), router.forwardedRoutes)
            collection.cancel()
        }
    }

    @Test
    fun summaryIsReadFromEngineSdkNotTheAppSidePlan() =
        runTest {
            // The Migration Complete summary (amount migrated / transfer count / duration) must come
            // from the engine's persisted migration data via the SDK, not the app-side plan (cleared on
            // completion). Pins that the VM queries the SDK's getMigrationSummary() and never reads the
            // now-obsolete plan for the summary.
            val summary =
                MigrationSummary(
                    totalMigratedZatoshi = 9_779_000_000L,
                    transferCount = 10,
                    firstMinedEpochSeconds = 1_785_281_502L,
                    lastMinedEpochSeconds = 1_785_283_542L,
                )
            val sdk =
                mockk<OrchardMigrationSdk> {
                    coEvery { getMigrationSummary() } returns summary
                }
            val vm =
                vm(
                    account = mockk<KeystoneAccount>(relaxed = true) { every { isSpendable } returns true },
                    orchardBalanceZatoshi = 500_000L,
                    router = FakeNavigationRouter(),
                    getOrchardMigrationSdk = mockk { coEvery { this@mockk("migration-account") } returns sdk },
                )

            vm.state.value // force lazy init to run (loadLce.execute reads the SDK summary)
            advanceUntilIdle()

            coVerify(exactly = 1) { sdk.getMigrationSummary() }
        }

    @Test
    fun residueVariantReadsTotalTransferredFromLiveIronwoodBalanceNotEngineSummary() =
        runTest {
            // MOB-1750: for isResidueOnly, "In Ironwood" must be the live Ironwood pool balance
            // (GetIronwoodBalanceUseCase) -- never the migration engine's campaign-scoped
            // getMigrationSummary(), which can genuinely have no rows for this account (e.g.
            // after a debug migration restart) even though the wallet's real Ironwood balance is
            // nonzero. Pins that the engine summary is never even queried for this variant, and
            // a mismatched summary value (999 ZEC) is ignored in favor of the real balance.
            val sdk =
                mockk<OrchardMigrationSdk> {
                    coEvery { getMigrationSummary() } returns
                        MigrationSummary(
                            totalMigratedZatoshi = 99_900_000_000L,
                            transferCount = 5,
                            firstMinedEpochSeconds = 1_785_281_502L,
                            lastMinedEpochSeconds = 1_785_283_542L,
                        )
                }
            val vm =
                vm(
                    account = mockk<KeystoneAccount>(relaxed = true) { every { isSpendable } returns true },
                    orchardBalanceZatoshi = 500_000L,
                    router = FakeNavigationRouter(),
                    args = MigrationCompleteArgs(isResidueOnly = true),
                    ironwoodBalanceZatoshi = 12_450_000L,
                    getOrchardMigrationSdk = mockk { coEvery { this@mockk("migration-account") } returns sdk },
                )

            val collectJob = launch { vm.state.collect {} }
            advanceUntilIdle()

            assertEquals(
                stringRes(Zatoshi(12_450_000L)),
                vm.state.value.content
                    ?.totalTransferred
            )
            coVerify(exactly = 0) { sdk.getMigrationSummary() }
            collectJob.cancel()
        }

    @Test
    fun durationDoesNotApplyThePrivacyFloorSinceBothTimestampsAreAlreadyMined() =
        runTest {
            // The displayed duration spans the campaign's first to last MINED transfer -- both
            // already public on-chain, so formatMigrationDuration's default pre-broadcast privacy
            // floor must not apply here (applyPrivacyFloor = false), or a short real span would be
            // inflated up to the floor (10 min testnet / 1 hour mainnet) instead of showing its
            // actual duration.
            val firstAt = 1_785_281_502L
            val spanSeconds = 120L // well under either privacy floor
            val summary =
                MigrationSummary(
                    totalMigratedZatoshi = 500_000L,
                    transferCount = 2,
                    firstMinedEpochSeconds = firstAt,
                    lastMinedEpochSeconds = firstAt + spanSeconds,
                )
            val sdk =
                mockk<OrchardMigrationSdk> {
                    coEvery { getMigrationSummary() } returns summary
                }
            val vm =
                vm(
                    account = mockk<KeystoneAccount>(relaxed = true) { every { isSpendable } returns true },
                    orchardBalanceZatoshi = 500_000L,
                    router = FakeNavigationRouter(),
                    getOrchardMigrationSdk = mockk { coEvery { this@mockk("migration-account") } returns sdk },
                )

            val collectJob = launch { vm.state.collect {} }
            advanceUntilIdle()

            val expected = stringRes(formatMigrationDuration(spanSeconds, applyPrivacyFloor = false))
            assertEquals(
                expected,
                vm.state.value.content
                    ?.duration
            )
            collectJob.cancel()
        }

    @Test
    fun isResidueOnlyArgPropagatesThroughToState() =
        runTest {
            // MOB-1750: MigrationCompleteArgs.isResidueOnly must reach MigrationCompleteState
            // unchanged — this is what MigrationCompleteScreen branches its copy/summary card on.
            val vm =
                vm(
                    account = mockk<KeystoneAccount>(relaxed = true) { every { isSpendable } returns true },
                    orchardBalanceZatoshi = 500_000L,
                    router = FakeNavigationRouter(),
                    args = MigrationCompleteArgs(isResidueOnly = true),
                )

            val collectJob = launch { vm.state.collect {} }
            advanceUntilIdle()

            assertEquals(
                true,
                vm.state.value.content
                    ?.isResidueOnly
            )
            collectJob.cancel()
        }

    @Test
    fun isResidueOnlyDefaultsToFalseForTheOriginalCelebrationVariant() =
        runTest {
            val vm =
                vm(
                    account = mockk<KeystoneAccount>(relaxed = true) { every { isSpendable } returns true },
                    orchardBalanceZatoshi = 500_000L,
                    router = FakeNavigationRouter(),
                    args = MigrationCompleteArgs(isResidueOnly = false),
                )

            val collectJob = launch { vm.state.collect {} }
            advanceUntilIdle()

            assertEquals(
                false,
                vm.state.value.content
                    ?.isResidueOnly
            )
            collectJob.cancel()
        }

    @Test
    fun unsupportedAccountsCannotOpenRemainderReview() = runTest {
        val viewOnly = mockk<ViewOnlyAccount>(relaxed = true) { every { isSpendable } returns false }
        val ledger = mockk<LedgerAccount>(relaxed = true)
        for (account in listOf<WalletAccount>(viewOnly, ledger)) {
            val router = FakeNavigationRouter()
            val destination = mockk<GetMigrationPrivacyOrReviewDestinationUseCase>()
            val vm = vm(
                account = account,
                orchardBalanceZatoshi = 500_000L,
                router = router,
                args = MigrationCompleteArgs(isResidueOnly = true),
                destination = destination,
            )
            val collection = launch { vm.state.collect {} }
            advanceUntilIdle()
            assertNotNull(vm.state.value.content).onReviewRemainder()
            advanceUntilIdle()
            assertNotNull(vm.state.value.error)
            coVerify(exactly = 0) { destination(any(), any()) }
            assertEquals(emptyList(), router.forwardedRoutes)
            collection.cancel()
        }
    }

    @Test
    fun accountLossClearsLoadedSummaryAndRejectsTheOldAction() = runTest {
        val current = MutableStateFlow(true)
        val router = FakeNavigationRouter()
        val destination = mockk<GetMigrationPrivacyOrReviewDestinationUseCase>()
        val vm = vm(
            account = mockk<ZodlAccount> { every { isSpendable } returns true },
            router = router,
            args = MigrationCompleteArgs(isResidueOnly = true),
            orchardBalanceZatoshi = 500_000L,
            destination = destination,
            current = current,
        )
        val collection = launch { vm.state.collect {} }
        advanceUntilIdle()
        val old = assertNotNull(vm.state.value.content)
        current.value = false
        old.onReviewRemainder()
        advanceUntilIdle()
        assertEquals(null, vm.state.value.content)
        assertNotNull(vm.state.value.error)
        coVerify(exactly = 0) { destination(any(), any()) }
        collection.cancel()
    }

    @Test
    fun remainingOrchardBalanceCanBeLeftInPlaceAndExistingLockStateIsRetained() = runTest {
        for (locked in listOf(false, true)) {
            val router = FakeNavigationRouter()
            val sdk = mockk<OrchardMigrationSdk>()
            val vm = vm(
                account = mockk<KeystoneAccount>(relaxed = true) { every { isSpendable } returns true },
                orchardBalanceZatoshi = 500_000L,
                router = router,
                args = MigrationCompleteArgs(isResidueOnly = true),
                dustLocked = locked,
                getOrchardMigrationSdk = mockk { coEvery { this@mockk("migration-account") } returns sdk },
            )
            val collectJob = launch { vm.state.collect {} }
            advanceUntilIdle()

            val content = assertNotNull(vm.state.value.content)
            assertNotNull(content.remainingDust)
            assertEquals(locked, content.hasLockRecord)
            content.onDone()
            advanceUntilIdle()

            assertEquals(1, router.backToRootCount)
            coVerify(exactly = 0) { sdk.lockRemainingOrchardBalance() }
            coVerify(exactly = 0) { sdk.proposeImmediateMigration() }
            coVerify(exactly = 0) { sdk.proposeImmediateMigration(any(), any(), any()) }
            collectJob.cancel()
        }
    }

    @Test
    fun failedReminderWriteStillReturnsHome() = runTest {
        val seen = mockk<HasSeenMigrationCompleteStorageProvider>(relaxed = true)
        coEvery { seen.markSeen("migration-account") } throws java.io.IOException()
        val router = FakeNavigationRouter()
        val vm = vm(
            seen = seen,
            account = mockk<KeystoneAccount>(relaxed = true) { every { isSpendable } returns true },
            orchardBalanceZatoshi = 0L,
            router = router,
        )
        advanceUntilIdle()
        invokeOnDone(vm)
        advanceUntilIdle()
        coVerify(exactly = 1) { seen.markSeen("migration-account") }
        assertEquals(1, router.backToRootCount)
    }

    @Test
    fun staleCompletionCannotCancelAReplacementAccountOrAuthorizeItsResidue() = runTest {
        val scheduler = mockk<MigrationScheduler>(relaxed = true)
        val seen = mockk<HasSeenMigrationCompleteStorageProvider>(relaxed = true)
        val destination = mockk<GetMigrationPrivacyOrReviewDestinationUseCase>()
        val sdk = mockk<GetOrchardMigrationSdkUseCase>()
        val vm = vm(
            seen = seen,
            account = mockk<KeystoneAccount>(relaxed = true),
            orchardBalanceZatoshi = 1L,
            router = FakeNavigationRouter(),
            args = MigrationCompleteArgs(accountKey = "previous"),
            getOrchardMigrationSdk = sdk,
            destination = destination,
            migrationScheduler = scheduler,
        )
        advanceUntilIdle()
        invokeOnDone(vm)
        invokeOnReviewRemainder(vm)
        advanceUntilIdle()
        coVerify(exactly = 0) { scheduler.cancel(any()) }
        coVerify(exactly = 0) { sdk(any()) }
        coVerify(exactly = 0) { seen.markSeen(any()) }
        coVerify(exactly = 0) { destination(any(), any()) }
    }

    private fun invokeOnDone(vm: MigrationCompleteVM) {
        val onDone = MigrationCompleteVM::class.java.getDeclaredMethod("onDone")
        onDone.isAccessible = true
        onDone.invoke(vm)
    }

    private fun invokeOnReviewRemainder(vm: MigrationCompleteVM) {
        val onReviewRemainder = MigrationCompleteVM::class.java.getDeclaredMethod("onReviewRemainder")
        onReviewRemainder.isAccessible = true
        onReviewRemainder.invoke(vm)
    }

    @Suppress("LongParameterList")
    private fun vm(
        seen: HasSeenMigrationCompleteStorageProvider = mockk(relaxed = true),
        account: WalletAccount,
        orchardBalanceZatoshi: Long,
        router: FakeNavigationRouter,
        args: MigrationCompleteArgs = MigrationCompleteArgs(),
        ironwoodBalanceZatoshi: Long = 0L,
        dustLocked: Boolean = false,
        current: MutableStateFlow<Boolean> = MutableStateFlow(true),
        getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase =
            mockk {
                coEvery { this@mockk("migration-account") } returns mockk(relaxed = true)
            },
        destination: GetMigrationPrivacyOrReviewDestinationUseCase = mockk(),
        permit: () -> Boolean = { true },
        migrationScheduler: MigrationScheduler = mockk(relaxed = true),
        migrationNotifier: MigrationNotifier = mockk(relaxed = true),
    ) = MigrationCompleteVM(
        args = args.copy(accountKey = args.accountKey ?: "migration-account"),
        getOrchardBalance =
            mockk<GetOrchardBalanceUseCase> {
                coEvery { this@mockk() } returns Zatoshi(orchardBalanceZatoshi)
            },
        getIronwoodBalance =
            mockk<GetIronwoodBalanceUseCase> {
                coEvery { this@mockk() } returns Zatoshi(ironwoodBalanceZatoshi)
            },
        hasSeenMigrationCompleteStorageProvider = seen,
        hasLockedOrchardDustStorageProvider =
            mockk<HasLockedOrchardDustStorageProvider>(relaxed = true) {
                every { observe("migration-account") } returns flowOf(dustLocked)
            },
        navigationRouter = router,
        errorStateMapper = mockk<ErrorMapperUseCase>(relaxed = true),
        getOrchardMigrationSdk = getOrchardMigrationSdk,
        destination = destination,
        migrationScheduler = migrationScheduler,
        migrationNotifier = migrationNotifier,
        migrationWrites = mockk<MigrationWalletWrites> {
            val owner = MigrationWriteOwner("migration-account", 0, 0)
            every { captureSelected() } returns owner
            every { currentAccount(owner) } answers { account.takeIf { current.value } }
            every { observeCurrent(owner) } returns current
            coEvery { capturePermit(owner) } returns permit
            coEvery { mutate<Unit, Unit>(owner, any(), any()) } returns null
            coEvery { updateForOwner(owner, any()) } coAnswers { secondArg<suspend () -> Boolean>().invoke() }
        },
        appAccess = mockk<AppAccessSession> { every { capture() } returns { true } },
        entryId = "migration-complete",
    )

    private class FakeNavigationRouter : NavigationRouter {
        var backToRootCount = 0
        val forwardedRoutes = mutableListOf<Any>()

        override fun forward(vararg routes: Any) {
            forwardedRoutes.addAll(routes)
        }

        override fun replace(vararg routes: Any) = Unit

        override fun replaceAll(vararg routes: Any) = Unit

        override fun replaceFrom(route: KClass<*>, vararg routes: Any) = Unit

        override fun back() = Unit

        override fun backTo(route: KClass<*>) = Unit

        override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) {
            val current = mockk<NavBackStackEntry> { every { id } returns "migration-complete" }
            val command = block(current) as? NavigationCommand.FromEntry
            when (val resolved = command?.resolve?.invoke(current)) {
                is NavigationCommand.Forward -> forwardedRoutes.addAll(resolved.routes)
                NavigationCommand.BackToRoot -> backToRootCount++
                else -> Unit
            }
        }

        override fun backToRoot() {
            backToRootCount++
        }

        override fun observePipeline(): Flow<BaseNavigationCommand> = emptyFlow()
    }
}
