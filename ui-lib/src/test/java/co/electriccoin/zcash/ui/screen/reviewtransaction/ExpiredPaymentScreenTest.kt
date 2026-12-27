package co.electriccoin.zcash.ui.screen.reviewtransaction

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h640dp")
class ExpiredPaymentScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun restoredEntryOffersOnlyBackAndCannotDismissAnotherVisit() {
        val entry = mockk<NavBackStackEntry> { every { id } returns "restored" }
        val registry = LifecycleRegistry.createUnsafe(entry)
        every { entry.lifecycle } returns registry
        registry.currentState = Lifecycle.State.RESUMED
        val pending = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        val router = mockk<NavigationRouter> { every { custom(capture(pending)) } returns Unit }
        compose.setContent { ZcashTheme { ExpiredPaymentScreen(entry, router) } }
        compose.onNodeWithText("Payment review expired").assertIsDisplayed()
        compose.onNodeWithText("Back").performClick()
        val back = assertIs<NavigationCommand.FromEntry>(pending.captured(entry))
        assertEquals(NavigationCommand.Back, back.resolve(entry))
        compose.runOnIdle { registry.currentState = Lifecycle.State.STARTED }
        assertNull(back.resolve(entry))
    }
}
