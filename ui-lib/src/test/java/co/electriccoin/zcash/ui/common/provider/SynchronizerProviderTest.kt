package co.electriccoin.zcash.ui.common.provider

import cash.z.ecc.android.sdk.Synchronizer
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SynchronizerProviderTest {
    @Test
    fun resetRevokesTheEngineBeforeTheSdkPublishesItsReplacement() {
        val old = mockk<Synchronizer>()
        val next = mockk<Synchronizer>()
        val published = MutableStateFlow<Synchronizer?>(old)
        val ownership = SynchronizerOwnership(published)
        assertTrue(ownership.current(old))
        ownership.retire()
        assertFalse(ownership.current(old))
        assertTrue(ownership.retiring(old))
        assertFalse(ownership.current(null))
        published.value = null
        assertTrue(ownership.current(null))
        ownership.retire()
        assertFalse(ownership.current(next))
        published.value = next
        assertFalse(ownership.current(null))
        assertTrue(ownership.current(next))
        assertFalse(ownership.current(old))
    }

    @Test
    fun retainsPreviousValueDuringRebuild() {
        assertEquals(
            "retained",
            resolveRetained(retained = "retained", current = null, hasWallet = true)
        )
    }

    @Test
    fun onlyRetainedObservationsLoseFreshness() {
        assertEquals(false, resolveRetained(true, null, true) { false })
        assertEquals(true, resolveRetained(false, true, true) { false })
        assertNull(resolveRetained(true, null, false) { false })
    }

    @Test
    fun replacesRetainedValue() {
        assertEquals(
            "replacement",
            resolveRetained(retained = "retained", current = "replacement", hasWallet = true)
        )
    }

    @Test
    fun clearsRetainedValueWithoutWallet() {
        assertNull(
            resolveRetained(
                retained = "retained",
                current = "current",
                hasWallet = false
            )
        )
    }
}
