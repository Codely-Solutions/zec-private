package co.electriccoin.zcash.ui.screen.send

import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.type.AddressType
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextReplacement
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
import co.electriccoin.zcash.ui.screen.send.model.RecipientAddressState
import co.electriccoin.zcash.ui.screen.send.model.maxMemo
import co.electriccoin.zcash.ui.screen.send.model.reviewMemo
import co.electriccoin.zcash.ui.screen.send.view.ChangedMemoRecipient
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
    fun counterShowsUsedBytesAndExplainsHowToRecoverFromAnOversizedMessage() {
        val memo = mutableStateOf(MemoState.new(""))
        compose.setContent {
            ZcashTheme {
                Box(Modifier.height(260.dp)) {
                    SendFormMemoTextField(true, memo.value, { memo.value = it })
                }
            }
        }
        compose.onNodeWithText("0 of 512 bytes").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("é".repeat(257))
        compose.onNodeWithText("Shorten your message. 514 bytes used, 512 allowed.").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("é".repeat(256))
        compose.onNodeWithText("512 of 512 bytes").assertIsDisplayed()
    }

    @Test
    fun memoBeforeAddressBindsOnValidationAndSurvivesAnOversizedEdit() {
        val memo = mutableStateOf(MemoState.new("first message"))
        val recipient = mutableStateOf(RecipientAddressState.new(""))
        compose.setContent { BindMemoRecipient(memo, recipient.value) }
        val first = RecipientAddressState.new("first", AddressType.Unified)
        val second = RecipientAddressState.new("second", AddressType.Unified)
        compose.runOnIdle { recipient.value = first }
        compose.runOnIdle {
            assertEquals(first.address, memo.value.recipient)
            recipient.value = second
        }
        compose.runOnIdle {
            assertEquals(null, second.maxMemo(memo.value))
            val long = MemoState.new("x".repeat(513)).bind(memo.value.recipient)
            val restored = with(MemoState.Saver) { checkNotNull(restore(checkNotNull(scope.save(long)))) }
            val shortened = MemoState.new("short").bind(restored.recipient)
            assertEquals(null, second.reviewMemo(Zatoshi(1), shortened))
            assertEquals("short", first.maxMemo(shortened))
        }
    }

    @Test
    fun changingTheRecipientRequiresAChoiceBeforeReviewOrMaxEvenAfterRestore() {
        val original = MemoState.new("reference", "first")
        val restored = with(MemoState.Saver) { checkNotNull(restore(checkNotNull(scope.save(original)))) }
        val first = RecipientAddressState.new("first", AddressType.Unified)
        val second = RecipientAddressState.new("second", AddressType.Unified)
        assertEquals("reference", first.reviewMemo(Zatoshi(1), restored))
        assertEquals(null, second.reviewMemo(Zatoshi(1), restored))
        assertEquals(null, second.maxMemo(restored))
        val memo = mutableStateOf(restored)
        compose.setContent {
            ZcashTheme {
                Column {
                    if (memo.value == restored) {
                        ChangedMemoRecipient(restored.text, second.address) { memo.value = it }
                    }
                }
            }
        }
        compose.onNodeWithText("reference").assertIsDisplayed()
        compose.onNodeWithText("Keep memo").performClick()
        compose.runOnIdle {
            assertEquals("reference", second.maxMemo(memo.value))
            assertEquals(null, first.reviewMemo(Zatoshi(1), memo.value))
            memo.value = restored
        }
        compose.onNodeWithText("Discard memo").performClick()
        compose.runOnIdle { assertEquals("", second.reviewMemo(Zatoshi(1), memo.value)) }
    }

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
