package co.electriccoin.zcash.ui.screen.viewingkey

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.platform.AndroidClipboard
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.nativeClipboardManager
import co.electriccoin.zcash.ui.common.usecase.PasteOwner
import co.electriccoin.zcash.ui.screen.viewingkey.importvk.ImportClipboard
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ImportClipboardTest {
    @Test
    fun nativeMenuCanCheckAvailabilityBeforeTheFieldReadsTheClip() = runTest {
        val manager = mockk<ClipboardManager>()
        every { manager.hasPrimaryClip() } returns true
        val data = mockk<ClipData>()
        every { data.itemCount } returns 1
        every { data.description } returns mockk { every { timestamp } returns 10L }
        every { data.getItemAt(0) } returns mockk { every { text } returns "fixture" }
        val entry = ClipEntry(data)
        val delegate = mockk<AndroidClipboard>()
        every { delegate.clipboardManager } returns manager
        coEvery { delegate.getClipEntry() } returns entry
        var owner: PasteOwner? = null
        val field = ImportClipboard(delegate) { owner = it }

        assertSame(manager, field.nativeClipboardManager)
        assertTrue(field.nativeClipboardManager.hasPrimaryClip())
        assertNull(owner)
        assertSame(entry, field.getClipEntry())
        assertTrue(owner?.matchesText("fixture") == true)
    }
}
