package co.electriccoin.zcash.ui

import android.app.Activity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import cash.z.ecc.android.bip39.Mnemonics
import cash.z.ecc.android.sdk.model.BlockHeight
import cash.z.ecc.android.sdk.model.SeedPhrase
import co.electriccoin.zcash.ui.common.usecase.RestoreWalletUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateSeedUseCase
import co.electriccoin.zcash.ui.design.KeyboardManager
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.LocalNavController
import co.electriccoin.zcash.ui.screen.restore.height.RestoreHeightTags
import co.electriccoin.zcash.ui.screen.restore.height.RestoreHeightVM
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSeedArgs
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSeedTag
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSeedVM
import co.electriccoin.zcash.ui.screen.restore.tor.RestoreTorArgs
import co.electriccoin.zcash.ui.screen.restore.tor.RestoreTorTags
import co.electriccoin.zcash.ui.screen.restore.tor.RestoreTorVM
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
        compose.onNodeWithTag(RestoreSeedTag.PASTE).performClick()
        compose.onNodeWithText(next).performClick()
        compose.onNodeWithTag(RestoreHeightTags.BLOCK_HEIGHT_FIELD).performTextInput(BIRTHDAY.toString())
        compose.onNodeWithTag(RestoreHeightTags.RESTORE_BTN).performClick()
        compose.onNodeWithTag(RestoreTorTags.RESTORE_BTN).assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(restoredWallet) }
    }

    @Test
    fun torDialogWithALostSessionReturnsToTheOriginalSeedEntry() {
        install()
        compose.onNodeWithTag(RestoreSeedTag.PASTE).assertIsDisplayed()
        compose.runOnIdle { controller.navigate(RestoreTorArgs("lost-session", BIRTHDAY)) }
        compose.onNodeWithTag(RestoreSeedTag.PASTE).assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(controller.currentBackStackEntry?.destination?.hasRoute<RestoreSeedArgs>() == true)
        }
    }

    private fun install() {
        val router = NavigationRouterImpl()
        val dependencies = module {
            viewModel {
                RestoreSeedVM(
                    router,
                    ValidateSeedUseCase(),
                    mockk { every { this@mockk() } returns fixture },
                    mockk(relaxed = true),
                )
            }
            viewModel { params -> RestoreHeightVM(params.get(), router) }
            viewModel { params -> RestoreTorVM(params.get(), params.get(), router, restore, mockk()) }
        }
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
                        NavHost(nav, startDestination = RestoreSeedArgs) { restoreScreens() }
                    }
                }
            }
        }
    }

    private companion object {
        const val BIRTHDAY = 600_000L
    }
}
