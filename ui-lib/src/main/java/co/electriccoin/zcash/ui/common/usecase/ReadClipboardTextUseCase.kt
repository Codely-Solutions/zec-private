package co.electriccoin.zcash.ui.common.usecase

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import co.electriccoin.zcash.spackle.getSystemService
import java.security.MessageDigest

internal class ClipboardPaste(val text: String, val owner: PasteOwner?)

class PasteOwner internal constructor(internal val timestamp: Long, text: String) {
    private val fingerprint = digest(text)

    internal fun matches(clip: ClipData): Boolean {
        if (timestamp <= 0 || clip.description.timestamp != timestamp || clip.itemCount != 1) return false
        val current = clip.getItemAt(0).text?.toString()
        return current != null && matchesText(current)
    }

    fun matchesText(value: String) = fingerprint.contentEquals(digest(value))

    companion object {
        fun fromClip(clip: ClipData): PasteOwner? {
            if (clip.itemCount != 1 || clip.description.timestamp <= 0) return null
            return clip.getItemAt(0).text?.let { PasteOwner(clip.description.timestamp, it.toString()) }
        }
    }

    private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
}

/**
 * Reads the primary clip as text, for an explicit, user-initiated paste.
 */
class ReadClipboardTextUseCase(
    private val context: Context
) {
    @Suppress("TooGenericExceptionCaught")
    internal operator fun invoke(): ClipboardPaste? =
        try {
            context.getSystemService<ClipboardManager>().primaryClip?.let { read(it) }
        } catch (_: RuntimeException) {
            null
        }

    private fun read(clip: ClipData): ClipboardPaste? {
        val item = clip.takeIf { it.itemCount > 0 }?.getItemAt(0) ?: return null
        return item.coerceToText(context)?.toString()?.takeIf { it.isNotBlank() }?.let { text ->
            ClipboardPaste(text, PasteOwner.fromClip(clip))
        }
    }
}
