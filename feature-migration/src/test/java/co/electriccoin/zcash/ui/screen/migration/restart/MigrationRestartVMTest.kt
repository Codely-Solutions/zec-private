package co.electriccoin.zcash.ui.screen.migration.restart

import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.fixture.AccountFixture
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import io.mockk.every
import java.util.UUID
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.LceContent
import co.electriccoin.zcash.ui.common.model.migration.LiveMigrationSnapshot
import co.electriccoin.zcash.ui.common.model.migration.LiveMigrationTransfer
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationSnapshotUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardBalanceUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationPlanReview
import co.electriccoin.zcash.ui.common.usecase.RestartMigrationUseCase
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Instant
import co.electriccoin.zcash.ui.design.R as DesignR

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationRestartVMTest {
    private val grant = MutableStateFlow(0L)
    private val appAccess = mockk<AppAccessSession> {
        every { grantChanges() } returns grant.map { Unit }
        every { captureCurrentGrant() } answers {
            val owner = grant.value
            { grant.value == owner }
        }
    }

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun nextOpensConfirmationAndConfirmRunsUseCaseAndNavigatesBack() =
        runTest {
            val owner = account("00000000-0000-0000-0000-000000000001")
            val release = CompletableDeferred<Boolean>()
            val restart = mockk<RestartMigrationUseCase> {
                coEvery { restartReviewed(any(), any(), any(), any()) } coAnswers { release.await() }
            }
            val router = mockk<NavigationRouter>(relaxed = true)
            val vm =
                MigrationRestartVM(
            args = MigrationRestartArgs(),
                    restartMigration = restart,
                    getMigrationSnapshot = fakeSnapshot(completed = 7, total = 11),
                    getOrchardBalance = fakeBalance(Zatoshi(307_000_000)),
                    getSelectedWalletAccount = mockk {
                        coEvery { this@mockk() } returns owner
                        every { current() } returns owner
                    },
                    navigationRouter = router,
                    errorStateMapper = fakeErrorMapper(),
                    appAccess = appAccess,
                    walletWriteAccess = WalletWriteAccess(),
                )

            // Load completes -> content present, no dialog.
            val loaded = vm.state.first { !it.isLoading }
            assertNull(loaded.content?.confirmationDialog)

            // Next opens the confirmation sheet.
            loaded.content
                ?.nextButton
                ?.onClick
                ?.invoke()
            val withDialog = vm.state.first { it.content?.confirmationDialog != null }
            val dialog = requireNotNull(withDialog.content?.confirmationDialog)

            // The confirmation copy is built from restartMigration_confirmMessage with the
            // remaining-balance StringResource and completed-count args (nested StringResource
            // format path) — see MigrationRestartVM.onNextClicked.
            val title = assertIs<StringResource.ByResource>(dialog.title)
            assertEquals(DesignR.string.restartMigration_confirmTitle, title.resource)
            val message = assertIs<StringResource.ByResource>(dialog.message)
            assertEquals(DesignR.string.restartMigration_confirmMessage, message.resource)
            assertContentEquals(listOf(stringRes(Zatoshi(307_000_000)), 7), message.args)

            dialog.onBack()
            dialog.primaryAction.onClick()
            val dismissed = vm.state.first { it.content?.let { screen -> screen.confirmationDialog == null } == true }
            requireNotNull(dismissed.content).nextButton.onClick()
            val beforeRelock = requireNotNull(
                vm.state.first { it.content?.confirmationDialog != null }.content?.confirmationDialog
            )
            dialog.onBack()
            dialog.primaryAction.onClick()
            grant.value += 1
            beforeRelock.primaryAction.onClick()
            advanceUntilIdle()
            coVerify(exactly = 0) { restart.restartReviewed(any(), any(), any(), any()) }

            val ready = requireNotNull(dismissed.content)
            ready.nextButton.onClick()
            val replacement = requireNotNull(
                vm.state.first { it.content?.confirmationDialog != null }.content?.confirmationDialog
            )

            replacement.primaryAction.onClick()
            replacement.primaryAction.onClick()
            val working = vm.state.first { it.content?.nextButton?.isLoading == true }
            assertFalse(requireNotNull(working.content).nextButton.isEnabled)
            ready.nextButton.onClick()
            advanceUntilIdle()
            assertNull(vm.state.value.content?.confirmationDialog)
            release.complete(true)
            advanceUntilIdle()
            val accountKeyId = owner.sdkAccount.accountUuid.toStorageKeyId()
            coVerify(exactly = 1) { restart.restartReviewed(accountKeyId, emptyList(), any(), any()) }
            verify(exactly = 1) { router.back() }
        }

    @Test
    fun confirmationRejectsAccountChangeWithoutCancellingTheOtherPlan() = runTest {
        var selected = account("00000000-0000-0000-0000-000000000001")
        val restart = mockk<RestartMigrationUseCase>(relaxed = true)
        val router = mockk<NavigationRouter>(relaxed = true)
        val vm = MigrationRestartVM(
            args = MigrationRestartArgs(),
            restartMigration = restart,
            getMigrationSnapshot = fakeSnapshot(completed = 1, total = 3),
            getOrchardBalance = fakeBalance(Zatoshi(307_000_000)),
            getSelectedWalletAccount = mockk {
                coEvery { this@mockk() } answers { selected }
                every { current() } answers { selected }
            },
            navigationRouter = router,
            errorStateMapper = fakeErrorMapper(),
            appAccess = appAccess,
            walletWriteAccess = WalletWriteAccess(),
        )
        requireNotNull(vm.state.first { it.content != null }.content).nextButton.onClick()
        val dialog = checkNotNull(
            vm.state.first { it.content?.confirmationDialog != null }.content?.confirmationDialog
        )
        selected = account("00000000-0000-0000-0000-000000000002")
        dialog.primaryAction.onClick()
        advanceUntilIdle()

        coVerify(exactly = 0) { restart.restartReviewed(any(), any(), any(), any()) }
        verify(exactly = 0) { router.back() }
    }

    @Test
    fun summaryRetryStaysWithItsOriginalForegroundVisit() = runTest {
        val owner = account("00000000-0000-0000-0000-000000000001")
        val ownerKey = owner.sdkAccount.accountUuid.toStorageKeyId()
        val route = MutableStateFlow<ActiveNavigationEntry?>(null)
        val router = mockk<NavigationRouter>(relaxed = true) {
            every { activeEntry } returns route
        }
        val failure = slot<LceContent.Error>()
        val errorMapper = mockk<ErrorMapperUseCase> {
            every { mapToState(capture(failure)) } returns mockk()
        }
        val snapshot = mockk<GetMigrationSnapshotUseCase> {
            coEvery { review(ownerKey) } throws IllegalStateException("Failed to read migration")
        }
        val vm = MigrationRestartVM(
            args = MigrationRestartArgs(ownerKey),
            restartMigration = mockk(),
            getMigrationSnapshot = snapshot,
            getOrchardBalance = fakeBalance(Zatoshi(0)),
            getSelectedWalletAccount = mockk {
                coEvery { this@mockk() } returns owner
                every { current() } returns owner
                every { observe() } returns flowOf(owner)
            },
            navigationRouter = router,
            errorStateMapper = errorMapper,
            appAccess = appAccess,
            walletWriteAccess = WalletWriteAccess(),
            sourceEntryId = "restart",
        )
        backgroundScope.launch { vm.state.collect {} }
        advanceUntilIdle()
        coVerify(exactly = 0) { snapshot.review(any<String>()) }

        route.value = ActiveNavigationEntry("restart", null)
        vm.state.first { it.error != null }
        failure.captured.restart()
        advanceUntilIdle()
        coVerify(exactly = 2) { snapshot.review(ownerKey) }

        val previousRetry = failure.captured.restart
        route.value = ActiveNavigationEntry("another", null)
        previousRetry()
        advanceUntilIdle()
        coVerify(exactly = 2) { snapshot.review(ownerKey) }
    }

    @Test
    fun losingTheAccountDuringSummaryReadReloadsWhenTheSameAccountReturns() = runTest {
        val owner = account("00000000-0000-0000-0000-000000000001")
        val ownerKey = owner.sdkAccount.accountUuid.toStorageKeyId()
        val accounts = MutableStateFlow<WalletAccount?>(owner)
        val route = MutableStateFlow<ActiveNavigationEntry?>(ActiveNavigationEntry("restart", null))
        val router = mockk<NavigationRouter>(relaxed = true) {
            every { activeEntry } returns route
        }
        val firstRead = CompletableDeferred<Unit>()
        val waiting = CompletableDeferred<Unit>()
        var calls = 0
        val snapshot = mockk<GetMigrationSnapshotUseCase> {
            coEvery { review(ownerKey) } coAnswers {
                if (++calls == 1) {
                    waiting.complete(Unit)
                    firstRead.await()
                }
                null
            }
        }
        val vm = MigrationRestartVM(
            args = MigrationRestartArgs(ownerKey),
            restartMigration = mockk(),
            getMigrationSnapshot = snapshot,
            getOrchardBalance = fakeBalance(Zatoshi(0)),
            getSelectedWalletAccount = mockk {
                coEvery { this@mockk() } returns owner
                every { current() } answers { accounts.value }
                every { observe() } returns accounts
            },
            navigationRouter = router,
            errorStateMapper = fakeErrorMapper(),
            appAccess = appAccess,
            walletWriteAccess = WalletWriteAccess(),
            sourceEntryId = "restart",
        )
        backgroundScope.launch { vm.state.collect {} }
        waiting.await()
        accounts.value = null
        firstRead.complete(Unit)
        advanceUntilIdle()
        assertNull(vm.state.value.content)

        accounts.value = owner
        vm.state.first { it.content != null }
        coVerify(exactly = 2) { snapshot.review(ownerKey) }
    }

    @Test
    fun finishedRestartDoesNotNavigateAfterItsGrantIsReplaced() = runTest {
        val owner = account("00000000-0000-0000-0000-000000000001")
        val release = CompletableDeferred<Boolean>()
        val restart = mockk<RestartMigrationUseCase> {
            coEvery { restartReviewed(any(), any(), any(), any()) } coAnswers { release.await() }
        }
        val active = MutableStateFlow<ActiveNavigationEntry?>(ActiveNavigationEntry("restart", null))
        val router = mockk<NavigationRouter>(relaxed = true) {
            every { activeEntry } returns active
        }
        val vm = MigrationRestartVM(
            args = MigrationRestartArgs(),
            restartMigration = restart,
            getMigrationSnapshot = fakeSnapshot(completed = 1, total = 3),
            getOrchardBalance = fakeBalance(Zatoshi(307_000_000)),
            getSelectedWalletAccount = mockk {
                coEvery { this@mockk() } returns owner
                every { current() } returns owner
                every { observe() } returns flowOf(owner)
            },
            navigationRouter = router,
            errorStateMapper = fakeErrorMapper(),
            appAccess = appAccess,
            walletWriteAccess = WalletWriteAccess(),
            sourceEntryId = "restart",
        )
        requireNotNull(vm.state.first { it.content != null }.content).nextButton.onClick()
        val dialog = requireNotNull(
            vm.state.first { it.content?.confirmationDialog != null }.content?.confirmationDialog
        )
        dialog.primaryAction.onClick()
        vm.state.first { it.content?.nextButton?.isLoading == true }
        grant.value += 1
        release.complete(true)
        advanceUntilIdle()
        verify(exactly = 0) { router.pendingNavigation }
        coVerify(exactly = 1) { restart.restartReviewed(any(), any(), any(), any()) }
    }

    private fun fakeSnapshot(
        completed: Int,
        total: Int,
    ): GetMigrationSnapshotUseCase {
        val transfers =
            (0 until total).map { index ->
                LiveMigrationTransfer(
                    id = index.toLong(),
                    index = index,
                    amountZatoshi = 0L,
                    scheduledHeight = 0L,
                    scheduledAt = Instant.fromEpochSeconds(0),
                    isSent = index < completed,
                    isProved = true,
                    action = null,
                    blocker = null,
                    expiryAt = null,
                    minedHeight = null,
                )
            }
        val snapshot = LiveMigrationSnapshot(transfers = transfers, preparations = emptyList(), tipHeight = 1_000L)
        return mockk { coEvery { review(any<String>()) } returns MigrationPlanReview(snapshot, emptyList()) }
    }

    private fun fakeBalance(zatoshi: Zatoshi): GetOrchardBalanceUseCase =
        mockk { coEvery { this@mockk(any()) } returns zatoshi }

    private fun account(uuid: String): WalletAccount = mockk {
        every { sdkAccount } returns AccountFixture.new(accountUuid = UUID.fromString(uuid))
    }

    private fun fakeErrorMapper(): ErrorMapperUseCase = mockk(relaxed = true)
}
