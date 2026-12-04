package co.electriccoin.zcash.ui.screen.restore.info

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.design.component.rememberScreenModalBottomSheetState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertIs

@OptIn(ExperimentalMaterial3Api::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SeedInfoRouteTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun refusedDismissalRestoresTheControlsAndANewTapCanClose() {
        val seedInfo = ActiveNavigationEntry("help", route = null)
        val resume = MutableStateFlow<ActiveNavigationEntry?>(seedInfo)
        val entry = mockk<NavBackStackEntry> { every { id } returns seedInfo.id }
        val shown = mutableStateOf(true)
        var allowed = false
        var popRequests = 0
        val router = mockk<NavigationRouter> {
            every { activeEntry } returns resume
            every { custom(any()) } answers {
                val find = firstArg<(NavBackStackEntry?) -> NavigationCommand?>()
                val command = assertIs<NavigationCommand.ForEntry>(find(entry))
                assertEquals(NavigationCommand.Back, command.buildCommand())
                popRequests++
                if (allowed) shown.value = false
                command.acknowledge(allowed)
            }
        }
        lateinit var sheet: SheetState
        lateinit var scope: CoroutineScope
        compose.setContent {
            sheet = rememberScreenModalBottomSheetState()
            scope = rememberCoroutineScope()
            ZcashTheme {
                if (shown.value) SeedInfoRoute(seedInfo.id, router, sheet)
            }
        }
        val app = RuntimeEnvironment.getApplication()
        val gotIt = app.getString(co.electriccoin.zcash.ui.design.R.string.restoreInfo_gotIt)
        val dismiss = compose.onNodeWithText(gotIt, ignoreCase = true).assertIsDisplayed()
        compose.runOnIdle { scope.launch { sheet.hide() } }
        dismiss.assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(SheetValue.Expanded, sheet.currentValue)
            assertEquals(1, popRequests)
            allowed = true
        }
        dismiss.performClick()
        dismiss.assertDoesNotExist()
        compose.runOnIdle { assertEquals(2, popRequests) }
    }
}
