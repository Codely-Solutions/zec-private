package co.electriccoin.zcash.ui.common

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class PreferenceChoiceSaveTest {
    @Test
    fun oneChoiceUntilStorageReturnsOrTheScreenCloses() = runTest {
        val requested = mutableListOf<Boolean>()
        val written = mutableListOf<Boolean>()
        val ready = CompletableDeferred<Unit>()
        val choice = PreferenceChoiceSave(this) {
            requested += it
            ready.await()
            written += it
        }

        choice.save(false)
        choice.save(true)
        runCurrent()
        assertEquals(false, choice.pending.value)
        assertEquals(listOf(false), requested)
        choice.cancel()
        runCurrent()
        assertNull(choice.pending.value)

        choice.save(true)
        runCurrent()
        choice.save(false)
        ready.complete(Unit)
        runCurrent()
        assertEquals(listOf(false, true), requested)
        assertEquals(listOf(true), written)
        assertNull(choice.pending.value)
    }

    @Test
    fun leavingBeforeTheWriteStartsReleasesTheChoice() = runTest {
        val choice = PreferenceChoiceSave(this) { error("Unexpected save") }
        choice.save(true)
        choice.cancel()
        runCurrent()
        assertNull(choice.pending.value)
    }
}
