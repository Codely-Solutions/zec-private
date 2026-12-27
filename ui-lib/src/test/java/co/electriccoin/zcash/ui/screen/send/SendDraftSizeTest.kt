package co.electriccoin.zcash.ui.screen.send

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.send.model.AmountState
import co.electriccoin.zcash.ui.screen.send.model.MemoState
import co.electriccoin.zcash.ui.screen.send.view.SendFormMemoTextField
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class SendDraftSizeTest {
    @get:Rule val compose = createComposeRule()
    private val scope = SaverScope { true }
    private val oversized = "7".repeat(600_000)

    @Test
    fun oversizedAmountsRestoreBlankWithoutRevivingTheOriginalPayment() {
        val saver = AmountState.getSaver(RuntimeEnvironment.getApplication())
        val off = ExchangeRateState.OptedOut
        val zec = AmountState.newFromZec(oversized, "", false, off)
        val fiat = AmountState.newFromFiat(oversized, false, off)
        for (input in listOf(zec, fiat)) {
            val saved = with(saver) { requireNotNull(scope.save(input)) }
            assertTrue(saved.toString().length < 512)
            val restored = assertIs<AmountState.Invalid>(saver.restore(saved))
            assertTrue(restored.value.isEmpty() && restored.fiatValue.isEmpty())
        }
    }

    @Test
    fun restoredOversizedMemoRequiresAnExplicitChoice() {
        fun roundTrip(value: String) = with(MemoState.Saver) {
            restore(requireNotNull(scope.save(MemoState.new(value))))
        }
        assertEquals(MemoState.new("keep"), roundTrip("keep"))
        val restored = assertIs<MemoState.TooLong>(roundTrip(oversized))
        assertEquals("", restored.text)
        val memo = mutableStateOf<MemoState>(restored)
        compose.setContent {
            ZcashTheme {
                SendFormMemoTextField(true, memo.value, { memo.value = it })
            }
        }
        compose.onNodeWithText("too long to restore", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Discard memo").performClick()
        compose.runOnIdle { assertEquals(MemoState.new(""), memo.value) }
    }
}
