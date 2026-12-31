package co.electriccoin.zcash.ui.screen.exportdata

import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.core.KoinApplication
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExportGateTest {
    private var dependencies: KoinApplication? = null

    @get:Rule(order = 0)
    val cleanup = object : ExternalResource() {
        override fun after() {
            dependencies?.close()
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    @Test
    fun directDestinationCannotRevealContentUntilApprovedAndReentryPromptsAgain() {
        var prompts = 0
        var response = CompletableDeferred<Boolean>()
        val revoked = CompletableDeferred<Unit>()
        val approval = mockk<ExportApproval>()
        coEvery { approval.request(ExportKind.HISTORY, any()) } coAnswers {
            prompts++
            if (response.await()) ({ !revoked.isCompleted }) else null
        }
        coEvery { approval.awaitRevocation(any()) } coAnswers { revoked.await() }
        val router = mockk<NavigationRouter>(relaxed = true)
        var exits = 0
        coEvery { router.sendVisit(any()) } coAnswers {
            exits++
            Unit
        }
        val context = koinApplication {
            modules(module {
                single { approval }
                single { router }
            })
        }.also { dependencies = it }
        lateinit var controller: NavHostController
        compose.setContent {
            KoinIsolatedContext(context) {
                ZcashTheme {
                    val nav = rememberNavController()
                    controller = nav
                    NavHost(nav, startDestination = "export") {
                        composable("export") { entry ->
                            ExportGate(entry, ExportKind.HISTORY) { Text("Approved content") }
                        }
                        composable("other") { Text("Other screen") }
                    }
                }
            }
        }
        compose.onNodeWithText("Approved content").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, prompts)
            response.complete(true)
        }
        compose.onNodeWithText("Approved content").assertIsDisplayed()
        compose.runOnIdle { revoked.complete(Unit) }
        compose.onNodeWithText("Approved content").assertDoesNotExist()
        compose.runOnIdle { controller.navigate("other") }
        compose.onNodeWithText("Other screen").assertIsDisplayed()
        compose.runOnIdle {
            response = CompletableDeferred()
            controller.popBackStack()
        }
        compose.onNodeWithText("Approved content").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(2, prompts)
            response.complete(false)
        }
        compose.mainClock.advanceTimeBy(3_000)
        compose.onNodeWithText("Approved content").assertDoesNotExist()
        val attempts = compose.runOnIdle { exits }
        compose.onNodeWithText("Back").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(attempts + 1, exits)
            assertEquals(2, prompts)
        }
        compose.onNodeWithText("Approved content").assertDoesNotExist()
    }
}
