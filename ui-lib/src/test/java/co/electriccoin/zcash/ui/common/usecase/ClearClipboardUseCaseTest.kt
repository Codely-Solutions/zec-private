package co.electriccoin.zcash.ui.common.usecase

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import co.electriccoin.zcash.spackle.AndroidApiVersion
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test

/**
 * [ClearClipboardUseCase] clears the primary clip where the platform can, never fails the paste that asked for it,
 * and overwrites it with an empty clip below Android 9, which has no API to clear it.
 */
class ClearClipboardUseCaseTest {
    private val clipboard = mockk<ClipboardManager>(relaxUnitFun = true)

    private val context =
        mockk<Context> {
            every { getSystemService(ClipboardManager::class.java) } returns clipboard
        }

    @BeforeTest
    fun setUp() {
        mockkObject(AndroidApiVersion)
        every { AndroidApiVersion.isAtLeastP } returns true
    }

    @AfterTest
    fun tearDown() {
        unmockkAll()
    }

    private fun original(): PasteOwner {
        val clip = mockk<ClipData>()
        every { clipboard.primaryClipDescription } returns mockk { every { timestamp } returns 42L }
        every { clipboard.primaryClip } returns clip
        every { clip.itemCount } returns 1
        every { clip.description } returns mockk { every { timestamp } returns 42L }
        every { clip.getItemAt(0) } returns mockk { every { text } returns "fixture" }
        return checkNotNull(PasteOwner.fromClip(clip))
    }

    @Test
    fun clearsThePrimaryClip() {
        ClearClipboardUseCase(context)(original())

        verify(exactly = 1) { clipboard.clearPrimaryClip() }
    }

    @Test
    fun aClipboardThatRefusesToBeClearedDoesNotFailTheCaller() {
        every { clipboard.clearPrimaryClip() } throws SecurityException("not the foreground app")

        ClearClipboardUseCase(context)(original())

        verify(exactly = 1) { clipboard.clearPrimaryClip() }
    }

    @Test
    fun belowAndroid9TheClipIsReplacedByAnEmptyOne() {
        every { AndroidApiVersion.isAtLeastP } returns false
        val empty = mockk<ClipData>()
        mockkStatic(ClipData::class)
        every { ClipData.newPlainText("", "") } returns empty

        ClearClipboardUseCase(context)(original())

        verify(exactly = 1) { clipboard.setPrimaryClip(empty) }
        verify(exactly = 0) { clipboard.clearPrimaryClip() }
    }

    @Test
    fun delayedClearRequiresOriginalTimestampAndText() {
        val owner = original()
        val clear = ClearClipboardUseCase(context)
        clear(PasteOwner(41L, "fixture"))
        clear(PasteOwner(42L, "other"))
        verify(exactly = 0) { clipboard.clearPrimaryClip() }
        clear(owner)
        verify(exactly = 1) { clipboard.clearPrimaryClip() }
    }

    @Test
    fun deniedClipboardAccessPreservesTheClip() {
        every { clipboard.primaryClipDescription } throws SecurityException()
        ClearClipboardUseCase(context)(PasteOwner(1L, "fixture"))
        verify(exactly = 0) { clipboard.clearPrimaryClip() }
    }
}
