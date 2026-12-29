package co.electriccoin.zcash.ui.common.usecase

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.spackle.getSystemService
import co.electriccoin.zcash.ui.common.repository.GiftCardLinkPrefixes
import java.security.MessageDigest

internal class ClipboardPaste(val text: String, val owner: PasteOwner?)

class PasteOwner internal constructor(internal val timestamp: Long, text: String) {
    private val fingerprint = digest(text)

    internal fun matches(clip: ClipData): Boolean {
        if (timestamp <= 0 || clip.description.timestamp != timestamp || clip.itemCount != 1) return false
        val current = clip.getItemAt(0).localPasteText()
        return current != null && matchesText(current)
    }

    fun matchesText(value: String) = fingerprint.contentEquals(digest(value))

    companion object {
        fun fromClip(clip: ClipData): PasteOwner? {
            if (clip.itemCount != 1 || clip.description.timestamp <= 0) return null
            return clip.getItemAt(0).localPasteText()?.let { PasteOwner(clip.description.timestamp, it) }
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

    // Payment links need a single literal text item. Never resolve clipboard URIs or intents.
    internal fun paymentLink(): String? = runCatchingRecoverable {
        context.getSystemService<ClipboardManager>().primaryClip?.paymentLinkText()
    }.getOrNull()

    private fun read(clip: ClipData): ClipboardPaste? {
        val item = clip.takeIf { it.itemCount == 1 }?.getItemAt(0) ?: return null
        return item.localPasteText()?.takeIf { it.isNotBlank() }?.let { text ->
            ClipboardPaste(text, PasteOwner.fromClip(clip))
        }
    }
}

// Restore and gift buttons must not open a provider stream or convert an intent into field text.
private fun ClipData.Item.localPasteText(): String? =
    text?.toString() ?: uri?.toString()?.takeIf(GiftCardLinkPrefixes::matches)

internal fun ClipData.paymentLinkText(): String? {
    val item = takeIf { itemCount == 1 }?.getItemAt(0) ?: return null
    return item.text?.takeIf { item.uri == null && item.intent == null }?.asPaymentLink()
}

internal fun CharSequence.asPaymentLink(): String? =
    takeIf { it.length <= MAX_PAYMENT_LINK_LENGTH }?.toString()?.trim()
        ?.takeIf { it.startsWith("zcash:") && it.none(Char::isWhitespace) }

private const val MAX_PAYMENT_LINK_LENGTH = 4096
