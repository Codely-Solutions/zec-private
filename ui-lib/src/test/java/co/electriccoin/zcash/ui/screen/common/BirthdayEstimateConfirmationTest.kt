package co.electriccoin.zcash.ui.screen.common

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.test.core.app.ApplicationProvider
import cash.z.ecc.android.sdk.SdkSynchronizer
import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.PendingNavigation
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.LceError
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.usecase.CreateHWWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetResyncDataFromHeightUseCase
import co.electriccoin.zcash.ui.common.usecase.ResyncErrorMapperUseCase
import co.electriccoin.zcash.ui.screen.connecthw.HWWalletEnrollment
import co.electriccoin.zcash.ui.screen.connecthw.HWWalletEnrollmentNavType
import co.electriccoin.zcash.ui.screen.connecthw.date.HWDateArgs
import co.electriccoin.zcash.ui.screen.connecthw.date.HWDateVM
import co.electriccoin.zcash.ui.screen.connecthw.estimation.HWEstimationArgs
import co.electriccoin.zcash.ui.screen.restore.date.RestoreDateArgs
import co.electriccoin.zcash.ui.screen.restore.date.RestoreDateVM
import co.electriccoin.zcash.ui.screen.restore.estimation.RestoreEstimationArgs
import co.electriccoin.zcash.ui.screen.resync.date.ResyncDateArgs
import co.electriccoin.zcash.ui.screen.resync.date.ResyncDateVM
import co.electriccoin.zcash.ui.screen.resync.estimation.ResyncEstimationArgs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class BirthdayEstimateConfirmationTest {
    @Test
    fun eachDateConsumerChecksTheVisibleMonthBeforeDuringAndAfterEstimation() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        mockkObject(SdkSynchronizer.Companion)
        try {
            val height = BlockHeight.new(500_000)
            val initial = YearMonth.of(2019, 6)
            var enrollmentReady = true
            val hwAccount = mockk<CreateHWWalletAccountUseCase> {
                every { isReady(any()) } answers { enrollmentReady }
                every { committedBirthday(any()) } returns null
                every { observeCommittedBirthday(any()) } returns flowOf(null)
                every { actionChanges(any()) } returns emptyFlow()
            }
            val resyncHeight = mockk<GetResyncDataFromHeightUseCase> { coEvery { this@mockk(any()) } returns initial }
            val errorMapper = ErrorMapperUseCase(mockk(), mockk(), mockk {
                every { captureWallet() } returns { false }
            })
            val resyncErrorMapper = ResyncErrorMapperUseCase(errorMapper)
            val restore = RestoreDateArgs("synthetic")
            val resync = ResyncDateArgs("test", height.value)
            val hardware = HWDateArgs(HWWalletEnrollment.Ledger)
            val navHost = NavHostController(ApplicationProvider.getApplicationContext())
            navHost.navigatorProvider.addNavigator(ComposeNavigator())
            navHost.graph = navHost.createGraph(startDestination = restore) {
                composable<RestoreDateArgs> {}
                composable<ResyncDateArgs> {}
                composable<HWDateArgs>(typeMap = HWWalletEnrollmentNavType.typeMap) {}
            }
            val pickers = listOf(
                Picker(restore, RestoreEstimationArgs(restore.sessionId, height.value)) { nav, entryId ->
                    RestoreDateVM(restore, nav, mockk(), errorMapper, entryId).let { it to it.state }
                },
                Picker(resync, ResyncEstimationArgs(resync.uuid, height.value)) { nav, entryId ->
                    ResyncDateVM(resync, nav, mockk(), resyncHeight, resyncErrorMapper, entryId).let { it to it.state }
                },
                Picker(hardware, HWEstimationArgs(hardware.enrollment, height.value)) { nav, entryId ->
                    HWDateVM(hardware, hwAccount, nav, mockk(), errorMapper, mockk(), entryId).let { it to it.state }
                },
            )
            for (picker in pickers) {
                navHost.navigate(picker.date)
                val current = assertNotNull(navHost.currentBackStackEntry)
                val ready = CompletableDeferred<BlockHeight>()
                coEvery { SdkSynchronizer.estimateBirthdayHeight(any(), any(), VersionInfo.NETWORK) } coAnswers {
                    ready.await()
                }
                val queued = PendingNavigation()
                val router = mockk<NavigationRouter>(relaxed = true) { every { pendingNavigation } returns queued }
                val (vm, states) = picker.create(router, current.id)
                val observe = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { states.collect {} }
                try {
                    runCurrent()

                    assertNotNull(states.value.content).confirmSelection { false }
                    runCurrent()
                    assertFalse(assertNotNull(states.value.content).primaryButton.isLoading)

                    var settled = true
                    assertNotNull(states.value.content).confirmSelection { settled }
                    runCurrent()
                    assertTrue(assertNotNull(states.value.content).primaryButton.isLoading)
                    settled = false
                    ready.complete(height)
                    runCurrent()
                    val held = assertNotNull(queued.commands.value[current.id])
                    assertEquals(false, held.deliveryReady?.invoke())
                    assertFalse(assertNotNull(states.value.content).primaryButton.isLoading)

                    settled = true
                    if (picker.date is HWDateArgs) enrollmentReady = false
                    coEvery { SdkSynchronizer.estimateBirthdayHeight(any(), any(), VersionInfo.NETWORK) } throws
                        IllegalStateException("isolated estimate failure")
                    val visible = assertNotNull(states.value.content)
                    visible.confirmSelection { settled }
                    runCurrent()
                    assertFalse(held.isStillAllowed())
                    val retry = assertIs<LceError.BottomSheet>(states.value.error).state.primaryAction
                    settled = false
                    assertEquals(visible.wheelConfirmation, assertNotNull(states.value.content).wheelConfirmation)
                    coEvery { SdkSynchronizer.estimateBirthdayHeight(any(), any(), VersionInfo.NETWORK) } returns height
                    settled = true
                    retry.onClick()
                    runCurrent()
                    assertNull(states.value.error)
                    val route = assertNotNull(queued.commands.value[current.id])
                    assertEquals(NavigationCommand.Forward(listOf(picker.estimate)), route.buildCommand())
                    assertTrue(route.isStillAllowed())
                    navHost.navigate(RestoreDateArgs("different synthetic request"))
                    assertNull(queued.commands.value[navHost.currentBackStackEntry?.id])
                    settled = false
                    assertEquals(false, route.deliveryReady?.invoke())
                    verify(exactly = 0) { router.forward(any()) }
                } finally {
                    observe.cancelAndJoin()
                    vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
                }
            }
            coVerify(exactly = 9) { SdkSynchronizer.estimateBirthdayHeight(any(), any(), VersionInfo.NETWORK) }
        } finally {
            unmockkObject(SdkSynchronizer.Companion)
            Dispatchers.resetMain()
        }
    }

    private data class Picker(
        val date: Any,
        val estimate: Any,
        val create: (NavigationRouter, String) -> Pair<ViewModel, StateFlow<LceState<BirthdayPickerState>>>,
    )
}
