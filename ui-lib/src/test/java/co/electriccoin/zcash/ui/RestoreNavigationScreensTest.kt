package co.electriccoin.zcash.ui

import android.app.Activity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navigation
import androidx.navigation.compose.rememberNavController
import cash.z.ecc.android.bip39.Mnemonics
import cash.z.ecc.android.sdk.model.BlockHeight
import cash.z.ecc.android.sdk.model.SeedPhrase
import co.electriccoin.zcash.ui.common.usecase.RestoreWalletUseCase
import co.electriccoin.zcash.ui.common.usecase.ClipboardPaste
import co.electriccoin.zcash.ui.common.usecase.ValidateSeedUseCase
import co.electriccoin.zcash.ui.common.viewmodel.SecretState
import co.electriccoin.zcash.ui.design.KeyboardManager
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.LocalNavController
import co.electriccoin.zcash.ui.screen.onboarding.Onboarding
import co.electriccoin.zcash.ui.screen.onboarding.view.Onboarding
import co.electriccoin.zcash.ui.screen.onboarding.view.OnboardingTags
import co.electriccoin.zcash.ui.screen.restore.height.RestoreHeightTags
import co.electriccoin.zcash.ui.screen.restore.height.RestoreHeightVM
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSeedArgs
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSeedTag
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSeedVM
import co.electriccoin.zcash.ui.screen.restore.tor.RestoreTorArgs
import co.electriccoin.zcash.ui.screen.restore.tor.RestoreTorTags
import co.electriccoin.zcash.ui.screen.restore.tor.RestoreTorVM
import co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScan
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.core.KoinApplication
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w392dp-h850dp")
class RestoreNavigationScreensTest {
    private var koin: KoinApplication? = null
    private lateinit var controller: NavHostController
    private val fixture = Mnemonics.MnemonicCode(ByteArray(32)).words.joinToString(" ") { it.concatToString() }
    private val restore = mockk<RestoreWalletUseCase>()
    private var restoredWallet = false

    @get:Rule(order = 0)
    val cleanup = object : ExternalResource() {
        override fun after() {
            koin?.close()
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    @Test
    fun manualRestorePassesTheOwningSeedThroughTheActualTorDialog() {
        coEvery { restore(any(), false, BlockHeight.new(BIRTHDAY)) } coAnswers {
            restoredWallet = firstArg<SeedPhrase>().joinToString() == fixture
        }
        install()
        val next = RuntimeEnvironment.getApplication().getString(R.string.general_next)
        openSeedEntry()
        compose.onNodeWithTag(RestoreSeedTag.PASTE).performClick()
        compose.onNodeWithText(next).performClick()
        val height = compose.onNodeWithTag(RestoreHeightTags.BLOCK_HEIGHT_FIELD)
        height.performTextInput("4294967296")
        compose.onNodeWithTag(RestoreHeightTags.RESTORE_BTN).assertIsNotEnabled()
        height.performTextClearance()
        height.performTextInput(BIRTHDAY.toString())
        compose.onNodeWithTag(RestoreHeightTags.RESTORE_BTN).performClick()
        compose.onNodeWithTag(RestoreTorTags.RESTORE_BTN).assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(restoredWallet) }
    }

    @Test
    fun lostRestoreSessionClearsTheDraftAndReturnsToSeedAboveOnboarding() {
        install()
        openSeedEntry()
        val next = RuntimeEnvironment.getApplication().getString(R.string.general_next)
        compose.onNodeWithTag(RestoreSeedTag.PASTE).performClick()
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText(next).fetchSemanticsNodes().isNotEmpty()
        }
        val original = compose.runOnIdle {
            val entry = checkNotNull(controller.currentBackStackEntry)
            controller.navigate(RestoreTorArgs("lost-session", BIRTHDAY))
            entry.id
        }
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.runOnIdle {
                controller.currentBackStackEntry?.let {
                    it.destination.hasRoute<RestoreSeedArgs>() && it.id != original
                } == true
            }
        }
        compose.runOnIdle {
            assertTrue(controller.previousBackStackEntry?.destination?.hasRoute<Onboarding>() == true)
        }
        awaitSeedEntry()
        compose.onNodeWithText(next).assertDoesNotExist()
    }

    @Test
    fun lostSessionAfterWalletStorageReturnsToContinueWithoutPromptingForAnotherPhrase() {
        var continued = 0
        install(secretState = SecretState.INCOMPLETE, onContinue = { continued++ })
        val continueLabel = RuntimeEnvironment.getApplication().getString(R.string.wallet_initialization_continue)
        compose.onNodeWithText(continueLabel).assertIsDisplayed()
        compose.runOnIdle { controller.navigate(RestoreTorArgs("lost-session", BIRTHDAY)) }
        compose.onNodeWithText(continueLabel).assertIsDisplayed().performClick()
        compose.onNodeWithTag(RestoreSeedTag.PASTE).assertIsNotDisplayed()
        compose.runOnIdle {
            assertTrue(controller.currentBackStackEntry?.destination?.hasRoute<Onboarding>() == true)
            assertEquals(1, continued)
        }
    }

    @Test
    fun aPaymentLinkWaitsWhileTheRestoreDialogAndSeedScreenOwnTheVisit() {
        val request = ExternalPaymentScanRequest()
        install(paymentRequest = request)
        val next = RuntimeEnvironment.getApplication().getString(R.string.general_next)
        openSeedEntry()
        compose.onNodeWithTag(RestoreSeedTag.PASTE).performClick()
        compose.onNodeWithText(next).performClick()
        compose.onNodeWithTag(RestoreHeightTags.BLOCK_HEIGHT_FIELD).performTextInput(BIRTHDAY.toString())
        compose.onNodeWithTag(RestoreHeightTags.RESTORE_BTN).performClick()
        compose.onNodeWithTag(RestoreTorTags.RESTORE_BTN).assertIsDisplayed()
        compose.runOnIdle { request.request() }
        compose.onNodeWithTag(RestoreTorTags.RESTORE_BTN).assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(request.changes.value)
            assertTrue(controller.popBackStack<RestoreSeedArgs>(inclusive = false))
        }
        awaitSeedEntry()
        compose.runOnIdle {
            assertTrue(request.changes.value)
            assertTrue(controller.popBackStack())
        }
        compose.onNodeWithText("External payment scanner fixture").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(!request.changes.value)
            assertTrue(controller.previousBackStackEntry?.destination?.hasRoute<Onboarding>() == true)
        }
    }

    private fun openSeedEntry() {
        compose.onNodeWithTag(OnboardingTags.RESTORE_EXISTING_WALLET).performClick()
        awaitSeedEntry()
    }

    private fun awaitSeedEntry() {
        // The seed form waits for validation and mnemonic suggestions on worker dispatchers.
        compose.waitUntil(timeoutMillis = 10_000) { compose.onNodeWithTag(RestoreSeedTag.PASTE).isDisplayed() }
    }

    private fun install(
        secretState: SecretState = SecretState.NONE,
        onContinue: () -> Unit = {},
        paymentRequest: ExternalPaymentScanRequest? = null,
    ) {
        val router = NavigationRouterImpl()
        val dependencies = module {
            paymentRequest?.let { request -> single { request } }
            viewModel {
                RestoreSeedVM(
                    router,
                    ValidateSeedUseCase(),
                    mockk { every { this@mockk() } returns ClipboardPaste(fixture, null) },
                    mockk(relaxed = true),
                )
            }
            viewModel { params -> RestoreHeightVM(params.get(), router) }
            viewModel { params -> RestoreTorVM(params.get(), params.get(), router, restore, mockk()) }
        }
        val continueSetup = onContinue.takeIf { secretState == SecretState.INCOMPLETE }
        val testKoin = koinApplication { modules(dependencies) }.also { koin = it }
        compose.setContent {
            KoinIsolatedContext(testKoin) {
                ZcashTheme {
                    val nav = rememberNavController()
                    controller = nav
                    val navigator = remember(nav) {
                        NavigatorImpl(
                            mockk<Activity>(), nav, KeyboardManager(false, null), mockk(), mockk(), mockk(),
                        )
                    }
                    LaunchedEffect(navigator) {
                        router.observePipeline().collect { command ->
                            when (command) {
                                is NavigationCommand -> navigator.executeCommand(command)
                                is CustomNavigationCommand -> navigator.executeCommand(command)
                            }
                        }
                    }
                    CompositionLocalProvider(LocalNavController provides nav) {
                        if (paymentRequest != null) ObserveExternalPaymentScan(secretState, navigator) { true }
                        NavHost(nav, startDestination = OnboardingGraph) {
                            navigation<OnboardingGraph>(startDestination = Onboarding) {
                                composable<Onboarding> {
                                    Onboarding(
                                        onImportWallet = { router.forward(RestoreSeedArgs) },
                                        onCreateWallet = { error("This fixture uses Restore") },
                                        continueWalletSetup = continueSetup,
                                    )
                                }
                                restoreScreens({ secretState }, { true })
                                composable<ThirdPartyScan> {
                                    androidx.compose.material3.Text("External payment scanner fixture")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val BIRTHDAY = 600_000L
    }
}
