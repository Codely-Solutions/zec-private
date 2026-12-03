package co.electriccoin.zcash.ui.screen.migration.torfailure

import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.screen.migration.progress.MigrationProgressArgs
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertNotNull

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationTorFailureVMTest {
    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun restoredFailureRouteReturnsToTheOriginalAccountsLiveProgress() =
        runTest {
            val router = mockk<NavigationRouter>(relaxed = true)
            val vm = vm(router)
            val collectJob = launch { vm.state.collect {} }
            advanceUntilIdle()

            assertNotNull(vm.state.value).onReturnToProgress()
            advanceUntilIdle()

            verify(exactly = 1) { router.replaceAll(MigrationProgressArgs("fixture-owner")) }
            verify(exactly = 0) { router.back() }
            collectJob.cancel()
        }

    @Test
    fun dismissingTheFailureReturnsToTheOriginalAccountsLiveProgress() =
        runTest {
            val router = mockk<NavigationRouter>(relaxed = true)
            val vm = vm(router)
            val collectJob = launch { vm.state.collect {} }
            advanceUntilIdle()

            assertNotNull(vm.state.value).onBack()
            advanceUntilIdle()

            verify(exactly = 1) { router.replaceAll(MigrationProgressArgs("fixture-owner")) }
            verify(exactly = 0) { router.back() }
            collectJob.cancel()
        }

    @Test
    fun aCoveredFailureSheetCannotReplaceTheCurrentRoute() = runTest {
        val router = mockk<NavigationRouter>(relaxed = true) {
            every { activeEntry } returns MutableStateFlow(ActiveNavigationEntry("cover", "Other"))
        }
        val vm = vm(router, sourceEntryId = "failure-sheet")
        val collected = launch { vm.state.collect {} }
        advanceUntilIdle()

        val current = assertNotNull(vm.state.value)
        current.onReturnToProgress()
        current.onBack()
        advanceUntilIdle()

        verify(exactly = 0) { router.replaceAll(any()) }
        verify(exactly = 0) { router.back() }
        collected.cancel()
    }

    private fun vm(
        router: NavigationRouter,
        sourceEntryId: String? = null,
    ) = MigrationTorFailureVM(
        navigationRouter = router,
        args = MigrationTorFailureArgs("fixture-owner", "current-attempt"),
        sourceEntryId = sourceEntryId,
    )
}
