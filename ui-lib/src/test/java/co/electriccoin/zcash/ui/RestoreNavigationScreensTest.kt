package co.electriccoin.zcash.ui

import android.app.Activity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.pressKey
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
        val next = pasteAndAwaitNext()
        compose.onNodeWithText(next).performClick()
        val height = compose.onNodeWithTag(RestoreHeightTags.BLOCK_HEIGHT_FIELD)
        height.performTextInput("4294967296")
        compose.onNodeWithTag(RestoreHeightTags.RESTORE_BTN).assertIsNotEnabled()
        val invalid = RuntimeEnvironment.getApplication().getString(
            R.string.restoreWallet_birthday_invalid,
            co.electriccoin.zcash.ui.common.model.VersionInfo.NETWORK.saplingActivationHeight.value.toString(),
            UInt.MAX_VALUE.toString()
        )
        compose.onNodeWithText(invalid).assertIsDisplayed()
        height.performTextClearance()
        compose.onNodeWithText(invalid).assertDoesNotExist()
        height.performTextInput(BIRTHDAY.toString())
        compose.onNodeWithTag(RestoreHeightTags.RESTORE_BTN).performClick()
        assertScanStart(BIRTHDAY)
        compose.onNodeWithTag(RestoreTorTags.RESTORE_BTN).assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(restoredWallet) }
    }

    @Test
    fun correctingTheScanHeightPreservesTorForThisRestore() {
        val corrected = BIRTHDAY - 1
        coEvery { restore(any(), true, BlockHeight.new(corrected)) } coAnswers {
            restoredWallet = firstArg<SeedPhrase>().joinToString() == fixture
        }
        install()
        compose.onNodeWithText(pasteAndAwaitNext()).performClick()
        val field = compose.onNodeWithTag(RestoreHeightTags.BLOCK_HEIGHT_FIELD)
        field.performTextInput(BIRTHDAY.toString())
        val review = compose.onNodeWithTag(RestoreHeightTags.RESTORE_BTN)
        review.performClick()
        val tor = compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.torSettingsSheet_title))
        tor.assertIsOff().performClick()
        tor.assertIsOn()
        compose.runOnIdle { controller.popBackStack() }
        field.performTextClearance()
        field.performTextInput(corrected.toString())
        review.performClick()
        assertScanStart(corrected)
        tor.assertIsOn()
        compose.onNodeWithTag(RestoreTorTags.RESTORE_BTN).performClick()
        compose.runOnIdle { assertTrue(restoredWallet) }
    }

    @Test
    fun returningToRecoveryRequiresAnExplicitTapBeforeShowingWords() {
        install()
        val next = pasteAndAwaitNext()
        compose.onNodeWithText(next).performClick()
        compose.onNodeWithTag(RestoreHeightTags.BLOCK_HEIGHT_FIELD).assertIsDisplayed()
        compose.runOnIdle { controller.popBackStack() }
        val show = RuntimeEnvironment.getApplication().getString(R.string.restore_show_words)
        compose.onNodeWithText(show).assertIsDisplayed()
        compose.onNodeWithTag(RestoreSeedTag.SEED_WORD_TEXT_FIELD).assertDoesNotExist()
        compose.onNodeWithTag(RestoreSeedTag.AUTOCOMPLETE_LAYOUT).assertDoesNotExist()
        compose.onNodeWithText(next).assertDoesNotExist()
        compose.onNodeWithText(show).performClick()
        awaitSeedEntry()
        compose.onNodeWithText(next).assertIsDisplayed()
    }

    @Test
    fun lostRestoreSessionClearsTheDraftAndReturnsToSeedAboveOnboarding() {
        install()
        val next = pasteAndAwaitNext()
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
        val next = pasteAndAwaitNext()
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
        val show = RuntimeEnvironment.getApplication().getString(R.string.restore_show_words)
        compose.onNodeWithText(show).assertIsDisplayed()
        compose.onNodeWithTag(RestoreSeedTag.PASTE).assertDoesNotExist()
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

    @Test
    fun correctingTheLastWordRestoresNextAfterBackspaceAndSuggestion() {
        install()
        val next = pasteAndAwaitNext()
        val word = fixture.substringAfterLast(' ')
        val field = compose.onAllNodesWithTag(RestoreSeedTag.SEED_WORD_TEXT_FIELD)[23]
        field.performTextClearance()
        compose.onNodeWithText(next).assertDoesNotExist()
        word.dropLast(1).forEach { field.performTextInput(it.toString()) }
        field.performTextInput("z")
        field.performKeyInput { pressKey(Key.Backspace) }
        val suggestions = compose.onNodeWithTag(RestoreSeedTag.AUTOCOMPLETE_LAYOUT)
        compose.waitUntil(timeoutMillis = 10_000) { suggestions.isDisplayed() }
        suggestions.performScrollToNode(hasText(word))
        compose.onNodeWithText(word).performClick()
        compose.onNodeWithText(next).performClick()
        compose.onNodeWithTag(RestoreHeightTags.BLOCK_HEIGHT_FIELD).assertIsDisplayed()
    }

    @Test
    fun unknownBirthdayCanUseTheEarliestHeightWithoutSkippingReview() {
        val earliest = co.electriccoin.zcash.ui.common.model.VersionInfo.NETWORK.saplingActivationHeight
        coEvery { restore(any(), false, earliest) } coAnswers {
            restoredWallet = firstArg<SeedPhrase>().joinToString() == fixture
        }
        install()
        val next = pasteAndAwaitNext()
        compose.onNodeWithText(next).performClick()
        val label = RuntimeEnvironment.getApplication().getString(R.string.restore_earliest_height)
        val fill = compose.onNodeWithText(label)
        fill.performClick()
        fill.assertIsNotEnabled()
        compose.onNodeWithText(earliest.value.toString()).assertIsDisplayed()
        compose.onNodeWithTag(RestoreHeightTags.BLOCK_HEIGHT_FIELD).performTextClearance()
        compose.onNodeWithTag(RestoreHeightTags.RESTORE_BTN).assertIsNotEnabled()
        fill.performClick()
        compose.onNodeWithTag(RestoreHeightTags.RESTORE_BTN).performClick()
        compose.runOnIdle { assertTrue(!restoredWallet) }
        assertScanStart(earliest.value)
        compose.onNodeWithTag(RestoreTorTags.RESTORE_BTN).assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(restoredWallet) }
    }

    private fun assertScanStart(height: Long) {
        val summary = RuntimeEnvironment.getApplication().getString(R.string.restore_scan_start, height.toString())
        compose.onNodeWithText(summary).assertIsDisplayed()
    }

    private fun pasteAndAwaitNext(): String {
        openSeedEntry()
        val next = RuntimeEnvironment.getApplication().getString(R.string.general_next)
        compose.onNodeWithTag(RestoreSeedTag.PASTE).performClick()
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText(next).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(next).assertIsDisplayed()
        return next
    }

    private fun openSeedEntry() {
        compose.onNodeWithTag(OnboardingTags.RESTORE_EXISTING_WALLET).performClick()
        awaitSeedEntry()
    }

    private fun awaitSeedEntry() {
        // The dictionary loads asynchronously.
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
                            mockk<Activity>(), nav, KeyboardManager(false, null), mockk(), mockk(),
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
