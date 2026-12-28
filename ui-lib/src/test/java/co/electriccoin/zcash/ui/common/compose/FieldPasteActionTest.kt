package co.electriccoin.zcash.ui.common.compose

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AndroidClipboard
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import co.electriccoin.zcash.ui.common.usecase.PasteOwner
import co.electriccoin.zcash.ui.design.component.ZashiTextField
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FieldPasteActionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun pasteActionDeliversTheClipToTheFieldAndMatchesOneEdit() {
        val manager = mockk<ClipboardManager>(relaxed = true)
        every { manager.hasPrimaryClip() } returns true
        val data = mockk<ClipData>()
        every { data.itemCount } returns 1
        var copiedAt = 10L
        every { data.description } returns mockk(relaxed = true) { every { timestamp } answers { copiedAt } }
        every { data.getItemAt(0) } returns ClipData.Item("sample text")
        val delegate = mockk<AndroidClipboard>(relaxed = true)
        every { delegate.clipboardManager } returns manager
        coEvery { delegate.getClipEntry() } returns ClipEntry(data)
        val paste = FieldPaste()
        val value = mutableStateOf("")
        val owners = mutableListOf<PasteOwner?>()
        compose.setContent {
            CompositionLocalProvider(LocalClipboard provides delegate) {
                CompositionLocalProvider(LocalClipboard provides walletClipboard()) {
                    ObserveFieldPaste(paste) {
                        ZcashTheme {
                            ZashiTextField(
                                value = value.value,
                                innerModifier = Modifier.testTag("sample"),
                                onValueChange = {
                                    owners += paste.take(it)
                                    value.value = it
                                }
                            )
                        }
                    }
                }
            }
        }
        val field = compose.onNodeWithTag("sample").performClick()
        field.performSemanticsAction(SemanticsActions.PasteText)
        compose.waitForIdle()
        assertEquals("sample text", value.value)
        assertTrue(owners.single()?.matchesText(value.value) == true)
        assertEquals(null, paste.take(value.value))

        copiedAt = 11L
        field.performTextInputSelection(TextRange(0, value.value.length))
        compose.waitForIdle()
        assertEquals(1, owners.size)
        field.performSemanticsAction(SemanticsActions.CopyText)
        compose.waitForIdle()
        val outgoing = slot<ClipEntry>()
        coVerify(exactly = 1) { delegate.setClipEntry(capture(outgoing)) }
        val clip = outgoing.captured.clipData
        assertEquals("sample text", clip.getItemAt(0).text.toString())
        assertTrue(clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
        field.performTextInputSelection(TextRange(0, value.value.length))
        field.performSemanticsAction(SemanticsActions.PasteText)
        compose.waitForIdle()
        assertEquals(listOf(10L, 11L), owners.map { it?.timestamp })
        field.performTextInputSelection(TextRange(1))
        compose.waitForIdle()
        assertEquals(2, owners.size)
        assertEquals(null, paste.take(value.value))
    }
}
