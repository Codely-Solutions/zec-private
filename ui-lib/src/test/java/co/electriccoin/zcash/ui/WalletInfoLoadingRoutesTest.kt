package co.electriccoin.zcash.ui

import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess

import android.app.Activity
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.usecase.BalancePools
import co.electriccoin.zcash.ui.common.usecase.GetBalancePoolsUseCase
import co.electriccoin.zcash.ui.common.usecase.WalletBackupData
import co.electriccoin.zcash.ui.common.usecase.WalletBackupLockoutDuration
import co.electriccoin.zcash.ui.common.usecase.WalletBackupMessageUseCase
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.KeyboardManager
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.balances.breakdown.BalanceBreakdownArgs
import co.electriccoin.zcash.ui.screen.balances.breakdown.BalanceBreakdownScreen
import co.electriccoin.zcash.ui.screen.balances.breakdown.BalanceBreakdownVM
import co.electriccoin.zcash.ui.screen.balances.spendable.SpendableBalanceArgs
import co.electriccoin.zcash.ui.screen.balances.spendable.SpendableBalanceScreen
import co.electriccoin.zcash.ui.screen.balances.spendable.SpendableBalanceVM
import co.electriccoin.zcash.ui.screen.home.HomeArgs
import co.electriccoin.zcash.ui.screen.home.backup.AndroidWalletBackupInfo
import co.electriccoin.zcash.ui.screen.home.backup.SeedBackupInfo
import co.electriccoin.zcash.ui.screen.home.backup.WalletBackupInfoViewModel
import co.electriccoin.zcash.ui.screen.walletbackup.AndroidWalletBackup
import co.electriccoin.zcash.ui.screen.walletbackup.WalletBackup
import co.electriccoin.zcash.ui.screen.walletbackup.WalletBackupViewModel
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import java.io.IOException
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
import co.electriccoin.zcash.ui.design.R as DesignR

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp")
class WalletInfoLoadingRoutesTest {
    private val pools = MutableStateFlow<BalancePools?>(null)
    private lateinit var controller: NavHostController
    private lateinit var backDispatcher: OnBackPressedDispatcher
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
    fun restoredWalletInfoRoutesHaveCloseAndSystemBackWhileDataIsUnavailable() {
        install()
        val close = RuntimeEnvironment.getApplication().getString(DesignR.string.general_close)
        for (route in listOf(SpendableBalanceArgs, BalanceBreakdownArgs, SeedBackupInfo)) {
            compose.runOnIdle { controller.navigate(route) }
            compose.onNodeWithText(close, ignoreCase = true).assertIsDisplayed().performClick()
            compose.onNodeWithText("Wallet home").assertIsDisplayed()

            compose.runOnIdle { controller.navigate(route) }
            compose.onNodeWithText(close, ignoreCase = true).assertIsDisplayed()
            compose.runOnIdle { requireNotNull(ShadowDialog.getLatestDialog()).onBackPressed() }
            compose.onNodeWithText("Wallet home").assertIsDisplayed()
        }
    }

    @Test
    fun restoredRecoveryPhraseCanCloseBeforeTheWalletLoads() {
        install()
        val back = RuntimeEnvironment.getApplication().getString(DesignR.string.general_back)
        val route = WalletBackup(isOpenedFromSeedBackupInfo = false)
        compose.runOnIdle { controller.navigate(route) }
        compose.onNodeWithContentDescription(back).assertIsDisplayed().performClick()
        compose.onNodeWithText("Wallet home").assertIsDisplayed()

        compose.runOnIdle { controller.navigate(route) }
        compose.onNodeWithContentDescription(back).assertIsDisplayed()
        compose.runOnIdle { backDispatcher.onBackPressed() }
        compose.onNodeWithText("Wallet home").assertIsDisplayed()
    }

    @Test
    fun breakdownDropsPreviousBalancesWhenTheCurrentSnapshotBecomesUnavailable() {
        install()
        val app = RuntimeEnvironment.getApplication()
        val close = app.getString(DesignR.string.general_close)
        val title = app.getString(R.string.balance_breakdown_title)

        compose.runOnIdle { controller.navigate(BalanceBreakdownArgs) }
        compose.onNodeWithText(close, ignoreCase = true).assertIsDisplayed()
        compose.runOnIdle {
            pools.value = BalancePools(Zatoshi(100), Zatoshi(10), Zatoshi(20), Zatoshi(30), Zatoshi(40))
        }
        compose.onNodeWithText(title).assertIsDisplayed()
        compose.runOnIdle { pools.value = null }
        compose.onNodeWithText(title).assertDoesNotExist()
        compose.onNodeWithText(close, ignoreCase = true).assertIsDisplayed()
    }

    @Test
    fun backupInfoRecoversAfterTheFirstConsentReadFails() {
        var reads = 0
        install(
            backupMessages = flowOf(WalletBackupData.Available(WalletBackupLockoutDuration.TWO_DAYS)),
            consent = flow {
                if (reads++ == 0) throw IOException("Synthetic preference read failure")
                emit(true)
            },
        )
        val app = RuntimeEnvironment.getApplication()
        val title = app.getString(R.string.smartBanner_help_backup_title)
        val acknowledge = app.getString(R.string.smartBanner_help_backup_acknowledge)

        compose.runOnIdle { controller.navigate(SeedBackupInfo) }
        compose.waitUntil(timeoutMillis = 4_000) {
            compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(title).assertIsDisplayed()
        compose.onNodeWithText(acknowledge).assertDoesNotExist()
    }

    private fun install(
        backupMessages: Flow<WalletBackupData> = flowOf(WalletBackupData.Unavailable),
        consent: Flow<Boolean> = flowOf(false),
    ) {
        val router = NavigationRouterImpl()
        val accounts = mockk<AccountDataSource> {
            every { selectedAccount } returns flowOf(null)
            every { allAccounts } returns MutableStateFlow(null)
        }
        val getPools = mockk<GetBalancePoolsUseCase> { every { observe() } returns pools }
        val rates = mockk<ExchangeRateRepository> {
            every { state } returns MutableStateFlow(ExchangeRateState.OptedOut)
        }
        val backup = mockk<WalletBackupMessageUseCase> {
            every { observe() } returns backupMessages
        }
        val dependencies = module {
            viewModel { params -> BalanceBreakdownVM(getPools, rates, router, params.get()) }
            viewModel { params -> SpendableBalanceVM(accounts, router, mockk(), params.get()) }
            viewModel { params ->
                WalletBackupInfoViewModel(
                    backup,
                    mockk { every { observe() } returns consent },
                    router,
                    mockk {
                        every { actionChanges(any()) } returns flowOf(Unit)
                        every { capture(any(), any()) } returns null
                    },
                    params.get(),
                )
            }
            viewModel { params ->
                WalletBackupViewModel(
                    backup,
                    mockk { every { observe() } returns emptyFlow() },
                    params.get(),
                    router,
                    mockk(),
                    mockk(),
                    mockk(),
                    mockk(),
                    AppAccessSession(),
                    mockk(),
                    WalletWriteAccess(),
                    params.get(),
                )
            }
        }
        val context = koinApplication { modules(dependencies) }.also { testContext = it }
        compose.setContent {
            KoinIsolatedContext(context) {
                ZcashTheme {
                    backDispatcher = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
                    val nav = rememberNavController()
                    controller = nav
                    val navigator = remember(nav) {
                        NavigatorImpl(mockk<Activity>(), nav, KeyboardManager(false, null))
                    }
                    LaunchedEffect(navigator) {
                        router.observePipeline().collect { command ->
                            when (command) {
                                is NavigationCommand -> navigator.executeCommand(command)
                                is CustomNavigationCommand -> navigator.executeCommand(command)
                            }
                        }
                    }
                    NavHost(nav, startDestination = HomeArgs) {
                        composable<HomeArgs> { Text("Wallet home") }
                        dialogComposable<SpendableBalanceArgs> { SpendableBalanceScreen(it.id) }
                        dialogComposable<BalanceBreakdownArgs> { BalanceBreakdownScreen(it.id) }
                        dialogComposable<SeedBackupInfo> { AndroidWalletBackupInfo(it.id) }
                        composable<WalletBackup> { AndroidWalletBackup(it.toRoute(), it.id) }
                    }
                }
            }
        }
        compose.onNodeWithText("Wallet home").assertIsDisplayed()
    }
}
