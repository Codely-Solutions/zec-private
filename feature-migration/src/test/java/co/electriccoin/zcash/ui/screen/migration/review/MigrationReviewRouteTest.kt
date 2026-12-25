package co.electriccoin.zcash.ui.screen.migration.review

import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.mockk.mockk
import io.mockk.verify
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.dp
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "en-w360dp-h780dp")
class MigrationReviewRouteTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun reviewSurvivesAuthenticationPauseButEndsOnDisposal() {
        val vm = mockk<MigrationReviewVM>(relaxed = true)
        val visible = mutableStateOf(true)
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        owner.lifecycle.currentState = Lifecycle.State.RESUMED
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                if (visible.value) BindReviewVisit(vm)
            }
        }
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.STARTED }
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.runOnIdle {
            verify(exactly = 1) { vm.beginVisit() }
            verify(exactly = 0) { vm.endVisit() }
            visible.value = false
        }
        compose.runOnIdle { verify(exactly = 1) { vm.endVisit() } }
    }

    @Test
    fun reviewShowsTheConnectionAndKeystoneSigningSteps() {
        val immediate = MigrationReviewState(
            mode = MigrationMode.IMMEDIATE,
            totalAmount = stringRes("1 ZEC"),
            estimatedDuration = stringRes("1 hour"),
            transfers = emptyList(),
            fee = stringRes("0.0001 ZEC"),
            requireTor = true,
            isKeystone = true,
            onConfirm = {},
            onBack = {},
        )
        val state = mutableStateOf(immediate)
        compose.setContent { ZcashTheme { MigrationReviewView(state.value) } }
        compose.onNodeWithText("Tor required").performScrollTo().assertExists()
        compose.runOnIdle { state.value = immediate.copy(requireTor = false) }
        compose.onNodeWithText("Wallet setting").assertExists()
        compose.onNodeWithText("Tor required").assertDoesNotExist()
        val scheduled = immediate.copy(mode = MigrationMode.AUTOMATIC)
        compose.runOnIdle { state.value = scheduled }
        compose.onNodeWithText("Scheduled transfers require Tor.").assertExists()
        compose.runOnIdle { state.value = scheduled.copy(requireTor = false) }
        compose.onNodeWithText("Scheduled transfers can be sent without Tor.").assertExists()
        compose.onNodeWithText("Scheduled transfers require Tor.").assertDoesNotExist()
        compose.onNodeWithText("Sign with Keystone", substring = true).assertExists()
        compose.onNodeWithText("Approve once", substring = true).assertDoesNotExist()
        compose.runOnIdle { state.value = scheduled.copy(alreadySigned = true) }
        compose.onNodeWithText("Already signed", substring = true).assertExists()
        compose.onNodeWithText("Sign with Keystone", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Resume migration", ignoreCase = true).assertIsDisplayed()
        compose.runOnIdle { state.value = scheduled.copy(completed = true, isKeystone = false) }
        compose.onNodeWithText("Migration Scheduled").assertExists()
        compose.onNodeWithText("Start Migration", ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText("Done", ignoreCase = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-w320dp-h520dp")
    fun largeTextKeepsTheScheduleAndApprovalReachable() {
        val amount = stringRes("1234.56789012 ZEC")
        val schedule = MigrationReviewState(
            mode = MigrationMode.AUTOMATIC,
            requireTor = true,
            totalAmount = amount,
            estimatedDuration = stringRes("1 hour"),
            transfers = listOf(MigrationReviewTransferState(1, 1, amount, null, stringRes("In 1 hour"))),
            onConfirm = {},
            onBack = {},
        )
        compose.setContent {
            val density = Density(LocalDensity.current.density, fontScale = 2f)
            CompositionLocalProvider(LocalDensity provides density) {
                ZcashTheme { MigrationReviewView(schedule) }
            }
        }
        compose.onNodeWithText("Start Migration", ignoreCase = true).assertIsDisplayed()
        val timeline = compose.onNode(hasScrollToIndexAction())
        val bounds = timeline.getUnclippedBoundsInRoot()
        assertTrue(bounds.bottom - bounds.top >= 48.dp, "Schedule viewport: $bounds")
        timeline.performScrollToNode(hasText("Transfer 1"))
        compose.onNodeWithText("Transfer 1").assertIsDisplayed()
        timeline.performScrollToNode(hasText("In 1 hour"))
        compose.onNodeWithText("In 1 hour").assertIsDisplayed()
        compose.onNodeWithText("Start Migration", ignoreCase = true).assertIsDisplayed()
    }
}
