package co.electriccoin.zcash.ui.screen.error

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.ObserveSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.WalletReportAccess
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.deletewallet.ResetZashiScreen
import io.mockk.CapturingSlot
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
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
import kotlin.test.assertIs
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp")
class SeedRecoveryDialogLayoutTest {
    private var application: KoinApplication? = null

    @get:Rule(order = 0)
    val closeContext = object : ExternalResource() {
        override fun after() {
            application?.close()
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    @Test
    fun anOrphanedResetClosesOnlyItsOriginalEntry() {
        val context = RuntimeEnvironment.getApplication()
        val navigation = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        val router = mockk<NavigationRouter> {
            every { custom(capture(navigation)) } returns Unit
        }
        val fixture = koinApplication {
            modules(module {
                single { router }
                single { NavigateToErrorUseCase(router) }
            })
        }.also { application = it }
        compose.setContent {
            KoinIsolatedContext(context = fixture) {
                ZcashTheme {
                    ResetZashiScreen("restored-reset", SeedRecoveryResetArgs("lost-owner"))
                }
            }
        }

        compose.onNodeWithText(context.getString(R.string.private_error_unavailable_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.general_close), ignoreCase = true)
            .assertIsDisplayed().performClick()
        compose.runOnIdle {
            val command = assertIs<NavigationCommand.ForEntry>(navigation.captured(null))
            assertEquals("restored-reset", command.sourceEntryId)
            assertEquals(NavigationCommand.Back, command.buildCommand())
        }
    }

    @Test
    fun resetReviewIsReachableAtLargeText() {
        val scene = renderSeedRecoveryDialog()
        val context = RuntimeEnvironment.getApplication()
        compose.onNodeWithText(context.getString(R.string.wallet_seed_recovery_failed_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.deleteWallet_title)).assertIsDisplayed().performClick()
        compose.runOnIdle {
            val command = assertIs<NavigationCommand.ForEntry>(scene.navigation.captured(null))
            assertEquals("seed-error", command.sourceEntryId)
            assertTrue(command.isStillAllowed())
            val replacement = assertIs<NavigationCommand.Replace>(command.buildCommand())
            val destination = assertIs<SeedRecoveryResetArgs>(replacement.routes.single())
            assertEquals(scene.errors.argsFor(scene.route), scene.errors.seedResetOwner(destination))
        }
    }

    @Test
    fun dismissingACoveredErrorStagesBackForItsOriginalEntry() {
        val scene = renderSeedRecoveryDialog()
        scene.activeEntry.value = ActiveNavigationEntry("scan-cover", null)
        val okay = RuntimeEnvironment.getApplication().getString(co.electriccoin.zcash.ui.design.R.string.general_ok)
        compose.onNodeWithText(okay, ignoreCase = true).assertIsDisplayed().performClick()
        compose.runOnIdle {
            val command = assertIs<NavigationCommand.ForEntry>(scene.navigation.captured(null))
            assertEquals("seed-error", command.sourceEntryId)
            assertEquals(NavigationCommand.Back, command.buildCommand())
            verify(exactly = 0) { scene.router.back() }
        }
    }

    private fun renderSeedRecoveryDialog(): SeedRecoveryScene {
        val active = MutableStateFlow<ActiveNavigationEntry?>(ActiveNavigationEntry("seed-error", null))
        val navigation = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        val router = mockk<NavigationRouter> {
            every { activeEntry } returns active
            every { pendingNavigation } returns null
            every { custom(capture(navigation)) } returns Unit
        }
        val access = AppAccessSession().apply { unlock() }
        val accounts = mockk<AccountDataSource> { every { selectedAccount } returns MutableStateFlow(null) }
        val reports = WalletReportAccess(
            access, WalletWriteAccess(), ObserveSelectedWalletAccountUseCase(accounts), router,
        )
        val errors = NavigateToErrorUseCase(router)
        val route = assertIs<ErrorDialog>(errors.stage(ErrorArgs.SeedRecoveryFailed { true }))
        val dependencies = module {
            single { access }
            single { errors }
            viewModel { parameters ->
                ErrorVM(parameters.get(), errors, router, mockk(), mockk(), reports, parameters.get(), parameters.get())
            }
        }
        val fixture = koinApplication { modules(dependencies) }.also { application = it }
        compose.setContent {
            KoinIsolatedContext(context = fixture) {
                ZcashTheme {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                        AndroidErrorDialog(route, "seed-error")
                    }
                }
            }
        }

        return SeedRecoveryScene(active, navigation, router, errors, route)
    }

    private data class SeedRecoveryScene(
        val activeEntry: MutableStateFlow<ActiveNavigationEntry?>,
        val navigation: CapturingSlot<(NavBackStackEntry?) -> NavigationCommand?>,
        val router: NavigationRouter,
        val errors: NavigateToErrorUseCase,
        val route: ErrorDialog,
    )
}
