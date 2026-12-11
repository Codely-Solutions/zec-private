package co.electriccoin.zcash.ui

import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.NavHostController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import co.electriccoin.zcash.ui.common.usecase.WalletBackupData
import co.electriccoin.zcash.ui.common.usecase.WalletBackupLockoutDuration
import co.electriccoin.zcash.ui.common.usecase.WalletBackupMessageUseCase
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.home.HomeArgs
import co.electriccoin.zcash.ui.screen.home.backup.SeedBackupInfo
import co.electriccoin.zcash.ui.screen.home.backup.WalletBackupInfoViewModel
import co.electriccoin.zcash.ui.screen.home.backup.walletBackupInfoDestination
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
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
import org.robolectric.shadows.ShadowDialog
import kotlin.test.assertTrue
import co.electriccoin.zcash.ui.design.R as DesignR

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp")
class WalletBackupInfoLoadingTest {
    private val messages = MutableStateFlow<WalletBackupData>(WalletBackupData.Unavailable)
    private lateinit var controller: NavHostController
    private var testContext: KoinApplication? = null

    @get:Rule(order = 0)
    val closeContext = object : ExternalResource() {
        override fun after() {
            testContext?.close()
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    @Suppress("DEPRECATION")
    @Test
    fun backupInfoCanBeClosedOrBackedOutWhileDataIsUnavailable() {
        install()
        val close = RuntimeEnvironment.getApplication().getString(DesignR.string.general_close)
        compose.runOnIdle { controller.navigate(SeedBackupInfo) }
        compose.onNodeWithText(close, ignoreCase = true).assertIsDisplayed().performClick()
        assertReturnedHome(close)

        compose.runOnIdle { controller.navigate(SeedBackupInfo) }
        compose.onNodeWithText(close, ignoreCase = true).assertIsDisplayed()
        compose.runOnIdle { requireNotNull(ShadowDialog.getLatestDialog()).onBackPressed() }
        assertReturnedHome(close)
    }

    @Test
    fun backupInfoShowsItsOrdinaryControlsWhenDataArrives() {
        install()
        val app = RuntimeEnvironment.getApplication()
        compose.runOnIdle { controller.navigate(SeedBackupInfo) }
        compose.onNodeWithText(app.getString(DesignR.string.general_close), ignoreCase = true).assertIsDisplayed()
        compose.runOnIdle { messages.value = WalletBackupData.Available(WalletBackupLockoutDuration.TWO_DAYS) }
        compose.onNodeWithText(app.getString(R.string.smartBanner_help_backup_title)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.smartBanner_help_backup_acknowledge)).assertExists()
    }

    private fun assertReturnedHome(close: String) {
        compose.onNodeWithText(close, ignoreCase = true).assertDoesNotExist()
        compose.runOnIdle { assertTrue(controller.currentDestination?.hasRoute<HomeArgs>() == true) }
    }

    private fun install() {
        val backup = mockk<WalletBackupMessageUseCase> { every { observe() } returns messages }
        val dependencies = module {
            viewModel {
                WalletBackupInfoViewModel(
                    backup,
                    mockk { every { observe() } returns flowOf(false) },
                    mockk(),
                    mockk { every { grant } returns MutableStateFlow(null) },
                )
            }
        }
        val context = koinApplication { modules(dependencies) }.also { testContext = it }
        compose.setContent {
            KoinIsolatedContext(context) {
                ZcashTheme {
                    val nav = rememberNavController()
                    controller = nav
                    NavHost(nav, startDestination = HomeArgs) {
                        composable<HomeArgs> { Text("Wallet home") }
                        walletBackupInfoDestination(nav)
                    }
                }
            }
        }
        compose.onNodeWithText("Wallet home").assertIsDisplayed()
    }
}
