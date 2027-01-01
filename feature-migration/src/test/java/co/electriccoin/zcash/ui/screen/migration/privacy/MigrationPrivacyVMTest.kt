package co.electriccoin.zcash.ui.screen.migration.privacy

import co.electriccoin.zcash.ui.common.model.LceError
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.NavigationOrigin
import co.electriccoin.zcash.ui.screen.migration.howitworks.MigrationHowItWorksArgs
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner
import io.mockk.every
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.screen.migration.battery.MigrationBatteryArgs
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.migration.review.MigrationReviewArgs
import co.electriccoin.zcash.ui.common.usecase.GetMigrationPrivacyOrReviewDestinationUseCase
import co.electriccoin.zcash.ui.screen.migration.howitworks.MigrationHowItWorksVM
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import co.electriccoin.zcash.ui.design.R as DesignR

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationPrivacyVMTest {
    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun confirmCarriesOptOutOnlyInTheCurrentAccountDraft() =
        runTest {
            val router = mockk<NavigationRouter>(relaxed = true)
            val vm = vm(router = router)
            val collectJob = launch { vm.state.collect {} }
            advanceUntilIdle()

            assertNotNull(vm.state.value).checkbox.onClick()
            advanceUntilIdle()
            assertNotNull(vm.state.value).onConfirm()
            advanceUntilIdle()

            verify(exactly = 1) { router.forward(MigrationBatteryArgs(owner, false, "recovery")) }
            collectJob.cancel()
        }

    @Test
    fun confirmCarriesThePrivacyPreferredDefault() =
        runTest {
            val router = mockk<NavigationRouter>(relaxed = true)
            val vm = vm(router = router)
            val collectJob = launch { vm.state.collect {} }
            advanceUntilIdle()

            val state = assertNotNull(vm.state.value)
            assertEquals(true, state.checkbox.isChecked)
            state.onConfirm()
            advanceUntilIdle()

            verify(exactly = 1) { router.forward(MigrationBatteryArgs(owner, true, "recovery")) }
            collectJob.cancel()
        }

    @Test
    fun immediateCarriesOnlyTheDisplayedChoiceIntoReview() = runTest {
        val router = mockk<NavigationRouter>(relaxed = true)
        val vm = vm(mode = MigrationMode.IMMEDIATE, router = router)
        val observer = launch { vm.state.collect {} }
        advanceUntilIdle()
        val state = assertNotNull(vm.state.value)

        assertEquals(true, state.checkbox.isChecked)
        state.onConfirm()
        verify(exactly = 1) { router.forward(MigrationReviewArgs(MigrationMode.IMMEDIATE, owner, true)) }
        state.checkbox.onClick()
        state.onConfirm()
        verify(exactly = 0) { router.forward(MigrationReviewArgs(MigrationMode.IMMEDIATE, owner, false)) }
        advanceUntilIdle()
        val optedOut = assertNotNull(vm.state.value)
        assertEquals(false, optedOut.checkbox.isChecked)
        assertEquals(stringRes(DesignR.string.migrationPrivacy_bodyImmediateOff), optedOut.body)
        assertEquals(stringRes(DesignR.string.migrationPrivacy_bodyImmediate), state.body)
        assertEquals(stringRes(DesignR.string.migration_common_continueWithoutTor), optedOut.confirmLabel)
        optedOut.onConfirm()
        verify(exactly = 1) { router.forward(MigrationReviewArgs(MigrationMode.IMMEDIATE, owner, false)) }
        observer.cancel()
    }

    @Test
    fun aFailedTorReadStaysOnTheScreenAndAllowsRetry() = runTest {
        val router = mockk<NavigationRouter>(relaxed = true)
        val route = mockk<GetMigrationPrivacyOrReviewDestinationUseCase>()
        val mode = MigrationMode.AUTOMATIC
        coEvery { route(mode, owner) } throws IllegalStateException("Tor preference unreadable")
        val selected = MigrationWriteOwner(owner, 1, 2)
        var current = true
        val writes = mockk<MigrationWalletWrites> {
            every { captureSelected() } returns selected
            coEvery { capturePermit(selected) } returns { current }
        }
        var resumed = false
        every { router.origins?.captureVisit("intro") } answers {
            val visit = resumed
            NavigationOrigin("intro") { visit == resumed }
        }
        val mapper = ErrorMapperUseCase(mockk(relaxed = true), mockk(relaxed = true))
        val vm = MigrationHowItWorksVM(
            router, mapper, route, MigrationHowItWorksArgs(owner), "intro", writes,
        )
        val observer = launch { vm.state.collect {} }
        advanceUntilIdle()
        val screen = assertNotNull(vm.state.value.content)
        screen.onContinue()
        screen.onContinue()
        advanceUntilIdle()
        coVerify(exactly = 1) { route(mode, owner) }
        verify(exactly = 0) { router.custom(any()) }
        val error = vm.state.value.error as LceError.BottomSheet
        resumed = true
        val next = MigrationBatteryArgs(owner, useTor = true)
        coEvery { route(mode, owner) } coAnswers {
            current = false
            next
        }
        error.state.primaryAction.onClick()
        advanceUntilIdle()
        coVerify(exactly = 2) { route(mode, owner) }
        verify(exactly = 0) { router.custom(any()) }
        current = true
        coEvery { route(mode, owner) } returns next
        screen.onContinue()
        advanceUntilIdle()
        verify(exactly = 1) { router.custom(any()) }
        observer.cancel()
    }

    private val owner = "reviewed-account"

    private fun vm(
        mode: MigrationMode = MigrationMode.AUTOMATIC,
        router: NavigationRouter = mockk(relaxed = true),
    ) = MigrationPrivacyVM(
        args = MigrationPrivacyArgs(mode, owner, restartId = "recovery".takeIf { mode == MigrationMode.AUTOMATIC }),
        navigationRouter = router,
    )
}
