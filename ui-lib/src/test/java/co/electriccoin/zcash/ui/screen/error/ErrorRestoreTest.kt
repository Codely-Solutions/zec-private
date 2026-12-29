package co.electriccoin.zcash.ui.screen.error

import androidx.compose.material3.Text
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.navigation.NavBackStackEntry
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import co.electriccoin.zcash.ui.design.component.rememberScreenModalBottomSheetState
import io.mockk.every
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.LocalNavController
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.FreshShieldedAddressUnavailableException
import co.electriccoin.zcash.ui.common.datasource.UnsupportedZip321PaymentCountException
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.SynchronizerError
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.dialogComposable
import kotlin.test.assertEquals
import co.electriccoin.zcash.ui.screen.home.HomeArgs
import co.electriccoin.zcash.ui.screen.integrations.IntegrationsArgs
import co.electriccoin.zcash.ui.screen.integrations.IntegrationsScreen
import co.electriccoin.zcash.ui.screen.more.MoreArgs
import io.mockk.mockk
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ErrorRestoreTest {
    @get:Rule val compose = createComposeRule()
    private val context = koinApplication {
        modules(module { single { NavigateToErrorUseCase(mockk()) } })
    }

    @After
    fun close() = context.close()

    private fun state(args: ErrorArgs) = ErrorVM(args, mockk(), mockk(), mockk()).state("error", null)

    @Test
    fun uncertainShieldingAsksForAnActivityCheckWithoutDeclaringFailure() {
        val result =
            SubmitResult.GrpcFailure(emptyList(), "private", SubmitResult.GrpcFailure.Reason.SDK_STATE_UNCERTAIN)
        val dialog = state(ErrorArgs.ShieldingError(result) { true })
        compose.setContent { ZcashTheme { DialogView(dialog) } }
        compose.onNodeWithText("Shielding status").assertIsDisplayed()
        compose.onNodeWithText("Check Activity before trying again.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("private", substring = true).assertDoesNotExist()
    }

    @Test
    fun rawErrorsNeverSupplyDialogInstructions() {
        val error = IllegalArgumentException("Synthetic private detail")
        val cases = listOf(
            ErrorArgs.General(error) to R.string.error_general_message,
            ErrorArgs.General(FreshShieldedAddressUnavailableException()) to R.string.private_fresh_address_unavailable,
            ErrorArgs.General(UnsupportedZip321PaymentCountException()) to R.string.private_single_payment_required,
            ErrorArgs.SyncError(SynchronizerError.Processor(error)) to R.string.private_sync_error,
            ErrorArgs.ShieldingGeneralError(error) { true } to R.string.shieldFunds_error_gprc_message,
            ErrorArgs.ShieldingError(SubmitResult.Failure(emptyList(), 1, error.message)) { true } to
                R.string.shieldFunds_error_gprc_message,
            ErrorArgs.ShieldingError(SubmitResult.Partial(emptyList(), listOf("private"))) { true } to
                R.string.private_shield_partial,
        )
        for ((args, resource) in cases) assertEquals(stringRes(resource), state(args).message)
    }

    @Test
    fun failedSyncReportOffersRetryWithoutRestartingSync() {
        var reports = 0
        val state = SyncErrorState.create(
            retry = { error("Unexpected wallet retry") },
            server = {},
            tor = {},
            support = { reports++ },
            back = {},
            status = ReportStatus.FAILED,
        )
        compose.setContent {
            ZcashTheme {
                SyncErrorContent(state, androidx.compose.foundation.layout.PaddingValues())
            }
        }
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        compose.onNodeWithText(app.getString(R.string.error_retry_share)).performScrollTo().assertIsDisplayed()
            .performClick()
        compose.runOnIdle { assertEquals(1, reports) }
    }

    @Test
    fun generalDialogRendersGuidanceAndDismissAction() {
        val view = state(ErrorArgs.General(IllegalArgumentException("Synthetic private detail")))
        compose.setContent { ZcashTheme { DialogView(view) } }
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        compose.onNodeWithText(app.getString(R.string.error_general_message)).assertIsDisplayed()
        compose.onNodeWithText("Synthetic private detail", substring = true).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.error_share_diagnostics)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(co.electriccoin.zcash.ui.design.R.string.general_ok)).assertIsDisplayed()
    }

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Test
    fun hiddenSyncSheetReopensAfterAnInterruptedDismissal() {
        val entry = mockk<NavBackStackEntry>()
        val lifecycle = LifecycleRegistry.createUnsafe(entry)
        every { entry.lifecycle } returns lifecycle
        lifecycle.currentState = Lifecycle.State.RESUMED
        lateinit var sheet: SheetState
        lateinit var scope: CoroutineScope
        var dismissals = 0
        val state = SyncErrorState.create({}, {}, {}, {}, { dismissals++ })
        compose.setContent {
            ZcashTheme {
                ResumedErrorSheet(entry) {
                    scope = rememberCoroutineScope()
                    sheet = rememberScreenModalBottomSheetState()
                    SyncErrorView(state, sheet)
                }
            }
        }
        compose.runOnIdle { scope.launch { sheet.hide() } }
        compose.runOnIdle {
            assertEquals(SheetValue.Hidden, sheet.currentValue)
            assertTrue(dismissals > 0)
            lifecycle.currentState = Lifecycle.State.STARTED
            lifecycle.currentState = Lifecycle.State.RESUMED
        }
        compose.runOnIdle { assertEquals(SheetValue.Expanded, sheet.currentValue) }
    }

    @Test
    fun restoredMenuWaitsForTheCoveringDialogAndBackReturnsHome() {
        lateinit var controller: NavHostController
        compose.setContent {
            val nav = rememberNavController()
            controller = nav
            CompositionLocalProvider(LocalNavController provides nav) {
                NavHost(nav, startDestination = HomeArgs) {
                    composable<HomeArgs> { Text("Wallet home") }
                    dialogComposable<IntegrationsArgs> { IntegrationsScreen(it) }
                    dialogComposable<ErrorDialog> { Text("Covering dialog") }
                    composable<MoreArgs> { Text("Settings menu") }
                }
            }
        }
        compose.runOnIdle {
            controller.navigate(IntegrationsArgs)
            controller.navigate(ErrorDialog("restored"))
        }
        compose.onNodeWithText("Covering dialog").assertIsDisplayed()
        compose.runOnIdle { controller.popBackStack() }
        compose.onNodeWithText("Settings menu").assertIsDisplayed()
        compose.runOnIdle { controller.popBackStack() }
        compose.onNodeWithText("Wallet home").assertIsDisplayed()
        compose.runOnIdle { assertTrue(controller.currentDestination?.hasRoute<HomeArgs>() == true) }
    }

    @Test
    fun missingProcessLocalErrorsReturnToTheUnderlyingWallet() {
        lateinit var controller: NavHostController
        compose.setContent {
            KoinIsolatedContext(context) {
                ZcashTheme {
                    val nav = rememberNavController()
                    controller = nav
                    CompositionLocalProvider(LocalNavController provides nav) {
                        NavHost(nav, startDestination = HomeArgs) {
                            composable<HomeArgs> { Text("Wallet home") }
                            dialogComposable<ErrorDialog> { AndroidErrorDialog(it) }
                            dialogComposable<ErrorBottomSheet> { AndroidErrorBottomSheet(it) }
                            dialogComposable<SyncErrorArgs> { SyncErrorScreen(it) }
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("Wallet home").assertIsDisplayed()
        for (route in listOf(ErrorDialog("gone"), ErrorBottomSheet("gone"), SyncErrorArgs("gone"))) {
            compose.runOnIdle { controller.navigate(route) }
            compose.waitForIdle()
            compose.runOnIdle { assertTrue(controller.currentDestination?.hasRoute<HomeArgs>() == true) }
        }
    }
}
