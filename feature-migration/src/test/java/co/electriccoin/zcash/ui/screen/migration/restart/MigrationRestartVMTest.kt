package co.electriccoin.zcash.ui.screen.migration.restart

import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.LceContent
import io.mockk.slot
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.migration.LiveMigrationSnapshot
import co.electriccoin.zcash.ui.common.model.migration.LiveMigrationTransfer
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationSnapshotUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardBalanceUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner
import co.electriccoin.zcash.ui.common.usecase.RestartMigrationUseCase
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import co.electriccoin.zcash.ui.design.R as DesignR

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationRestartVMTest {
    private val original = MigrationWriteOwner("reviewed", 1, 2)
    private val selected = MutableStateFlow(true)
    private val account = mockk<WalletAccount>()
    private var unlocked = true
    private val access = mockk<AppAccessSession> { every { capture() } returns { unlocked } }
    private val writer = mockk<MigrationWalletWrites> {
        every { captureSelected() } returns original
        every { currentAccount(original) } answers { account.takeIf { selected.value } }
        every { observeCurrent(original) } returns selected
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
    fun dismissingFailedRestartLoadExitsOnlyOnce() = runTest {
        val router = mockk<NavigationRouter>(relaxed = true)
        val error = slot<LceContent.Error>()
        val mapper = fakeErrorMapper()
        every { mapper.mapToState(capture(error)) } returns mockk(relaxed = true)
        val vm = MigrationRestartVM(
            writes = writer,
            access = access,
            entryId = "restart",
            restartMigration = mockk(),
            getMigrationSnapshot = fakeSnapshot(completed = 1, total = 2),
            getOrchardBalance = mockk { coEvery { this@mockk() } throws IllegalStateException("Unavailable") },
            navigationRouter = router,
            errorStateMapper = mapper,
        )
        assertNull(vm.state.first { it.error != null }.content)
        error.captured.dismiss()
        error.captured.dismiss()
        verify(exactly = 1) { router.custom(any()) }
    }

    @Test
    fun nextOpensConfirmationAndConfirmRunsUseCaseAndNavigatesBack() =
        runTest {
            val restart = mockk<RestartMigrationUseCase> {
                coEvery { restartReviewed(original, any(), any()) } returns true
            }
            val router = mockk<NavigationRouter>(relaxed = true)
            val vm =
                MigrationRestartVM(
                    writes = writer,
                    access = access,
                    entryId = "restart",
                    restartMigration = restart,
                    getMigrationSnapshot = fakeSnapshot(completed = 7, total = 11),
                    getOrchardBalance = fakeBalance(Zatoshi(307_000_000)),
                    navigationRouter = router,
                    errorStateMapper = fakeErrorMapper(),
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

            // Confirm restart runs the use case and pops back.
            repeat(2) { dialog.primaryAction.onClick() }
            advanceUntilIdle()
            coVerify(exactly = 1) { restart.restartReviewed(original, any(), any()) }
            verify { router.custom(any()) }
        }

    @Test
    fun aRefusedRestartKeepsTheScreenOpen() =
        runTest {
            val restart = mockk<RestartMigrationUseCase> {
                coEvery { restartReviewed(original, any(), any()) } returns false
            }
            val router = mockk<NavigationRouter>(relaxed = true)
            val vm =
                MigrationRestartVM(
                    writes = writer,
                    access = access,
                    entryId = "restart",
                    restartMigration = restart,
                    getMigrationSnapshot = fakeSnapshot(completed = 7, total = 11),
                    getOrchardBalance = fakeBalance(Zatoshi(307_000_000)),
                    navigationRouter = router,
                    errorStateMapper = fakeErrorMapper(),
                )

            requireNotNull(vm.state.first { !it.isLoading }.content).nextButton.onClick()
            val withDialog = vm.state.first { it.content?.confirmationDialog != null }
            requireNotNull(withDialog.content?.confirmationDialog).primaryAction.onClick()
            advanceUntilIdle()

            coVerify(exactly = 1) { restart.restartReviewed(original, any(), any()) }
            verify(exactly = 0) { router.custom(any()) }
        }

    @Test
    fun staleConfirmationsCannotCancelAnotherPlan() = runTest {
        val restart = mockk<RestartMigrationUseCase>()
        val vm = MigrationRestartVM(
            restart, fakeSnapshot(1, 3), fakeBalance(Zatoshi(42)), mockk(relaxed = true),
            fakeErrorMapper(), writer, access, "restart",
        )
        suspend fun open() = run {
            requireNotNull(vm.state.first { it.content != null }.content).nextButton.onClick()
            requireNotNull(vm.state.first { it.content?.confirmationDialog != null }.content?.confirmationDialog)
        }
        val dismissed = open()
        dismissed.onBack()
        advanceUntilIdle()
        val paused = open()
        dismissed.primaryAction.onClick()
        vm.endVisit()
        paused.primaryAction.onClick()
        advanceUntilIdle()
        val locked = open()
        unlocked = false
        locked.primaryAction.onClick()
        advanceUntilIdle()
        unlocked = true
        val changed = open()
        selected.value = false
        changed.primaryAction.onClick()
        advanceUntilIdle()
        assertNull(vm.state.first { !it.isLoading && it.content == null }.content)
        coVerify(exactly = 0) { restart.restartReviewed(any(), any(), any()) }
    }

    @Test
    fun returningAfterAnAdmittedCancellationCannotRestartAgain() = runTest {
        val router = mockk<NavigationRouter>(relaxed = true)
        val result = CompletableDeferred<Boolean>()
        val restart = mockk<RestartMigrationUseCase> {
            coEvery { restartReviewed(original, any(), any()) } coAnswers { result.await() }
        }
        val vm = MigrationRestartVM(
            restart, fakeSnapshot(1, 3), fakeBalance(Zatoshi(42)), router, fakeErrorMapper(),
            writer, access, "restart",
        )
        val collect = launch { vm.state.collect {} }
        val review = requireNotNull(vm.state.first { !it.isLoading }.content)
        review.nextButton.onClick()
        val displayed = vm.state.first { it.content?.confirmationDialog != null }
        val dialog = requireNotNull(displayed.content?.confirmationDialog)
        dialog.primaryAction.onClick()
        advanceUntilIdle()
        vm.endVisit()
        collect.cancel()
        result.complete(true)
        advanceUntilIdle()
        verify(exactly = 0) { router.custom(any()) }
        review.nextButton.onClick()
        val returned = requireNotNull(vm.state.first { !it.isLoading }.content)
        assertNull(returned.summary)
        assertNull(returned.confirmationDialog)
        returned.nextButton.onClick()
        verify(exactly = 1) { router.custom(any()) }
        coVerify(exactly = 1) { restart.restartReviewed(original, any(), any()) }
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
        return mockk { coEvery { this@mockk(original.accountKey) } returns snapshot }
    }

    private fun fakeBalance(zatoshi: Zatoshi): GetOrchardBalanceUseCase =
        mockk { coEvery { this@mockk() } returns zatoshi }

    private fun fakeErrorMapper(): ErrorMapperUseCase = mockk(relaxed = true)
}
