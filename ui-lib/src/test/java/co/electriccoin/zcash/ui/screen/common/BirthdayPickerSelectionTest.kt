package co.electriccoin.zcash.ui.screen.common

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.YearMonthWheelConfirmation
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.YearMonth
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BirthdayPickerSelectionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun measuredWheelChangeRevokesConfirmationBeforeTheScreenAcceptsItsDate() {
        val initial = YearMonth.of(2020, 4)
        val changed = initial.plusMonths(1)
        val selected = mutableStateOf(initial)
        var proposed = initial
        var confirmed: (() -> Boolean)? = null
        val attached = mutableStateOf(true)
        val wheelConfirmation = YearMonthWheelConfirmation()
        compose.setContent {
            if (!attached.value) return@setContent
            ZcashTheme {
                BirthdayPickerView(
                    BirthdayPickerState(
                        title = null,
                        message = stringRes(R.string.recovery_start_month),
                        logo = null,
                        selection = selected.value,
                        onYearMonthChange = { proposed = it },
                        primaryButton = ButtonState(stringRes("Next")),
                        wheelConfirmation = wheelConfirmation,
                        confirmSelection = { confirmed = it },
                        secondaryButton = null,
                        dialogButton = null,
                        onBack = {},
                    )
                )
            }
        }
        val next = compose.onNodeWithText("Next")
        next.assertIsEnabled().performClick()
        val original = compose.runOnIdle { assertNotNull(confirmed) }
        compose.runOnIdle { assertTrue(original()) }

        compose.onAllNodes(hasScrollToIndexAction())[0].performScrollToIndex(4)
        next.assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(changed, proposed)
            assertFalse(original())
            selected.value = proposed
        }
        next.assertIsEnabled().performClick()
        val selectedBeforeRecreation = compose.runOnIdle {
            val current = assertNotNull(confirmed)
            assertTrue(current())
            assertFalse(original())
            attached.value = false
            current
        }
        compose.runOnIdle {
            assertFalse(selectedBeforeRecreation())
            attached.value = true
        }
        compose.runOnIdle {
            assertTrue(selectedBeforeRecreation())
            assertFalse(original())
        }
    }

    @Test
    @Config(qualifiers = "es-w400dp-h840dp-411dpi")
    fun finalMonthAndTruncatedYearCanBeConfirmedAtFractionalDensity() {
        val selected = mutableStateOf(YearMonth.of(2020, 4))
        val confirmed = mutableListOf<YearMonth>()
        val wheelConfirmation = YearMonthWheelConfirmation()
        compose.setContent {
            ZcashTheme {
                BirthdayPickerView(
                    BirthdayPickerState(
                        title = null,
                        message = stringRes(R.string.recovery_start_month),
                        logo = null,
                        selection = selected.value,
                        onYearMonthChange = { selected.value = it },
                        primaryButton = ButtonState(stringRes("Next")),
                        wheelConfirmation = wheelConfirmation,
                        confirmSelection = {
                            assertTrue(it())
                            confirmed += selected.value
                        },
                        secondaryButton = null,
                        dialogButton = null,
                        onBack = {},
                    )
                )
            }
        }
        compose.onNodeWithText("Elige el mes", substring = true).assertIsDisplayed()
        assertEquals(411, compose.activity.resources.displayMetrics.densityDpi)
        val next = compose.onNodeWithText("Next")
        val wheels = compose.onAllNodes(hasScrollToIndexAction())
        wheels[0].performScrollToIndex(11)
        compose.runOnIdle { assertEquals(YearMonth.of(2020, 12), selected.value) }
        next.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()

        wheels[1].performScrollToIndex(0)
        compose.runOnIdle { assertEquals(YearMonth.of(2018, 12), selected.value) }
        next.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(listOf(YearMonth.of(2020, 12), YearMonth.of(2018, 12)), confirmed)
        }
    }
}
