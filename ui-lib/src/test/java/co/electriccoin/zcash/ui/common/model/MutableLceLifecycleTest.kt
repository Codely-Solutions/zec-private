package co.electriccoin.zcash.ui.common.model

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MutableLceLifecycleTest {
    @Test
    fun anIdleSiblingCannotClearALoadFailureWhenCollectionStartsLate() = runTest {
        val load = MutableLce<Unit>(backgroundScope)
        val action = MutableLce<Unit>(backgroundScope)
        load.execute { error("initial") }
        runCurrent()
        val errors = groupLce(load, action).error
        var exits = 0
        val first = assertNotNull(errors.first()).exitOnLoadFailure(load) { exits++ }
        first.restart()
        runCurrent()
        first.dismiss()
        assertEquals(0, exits)
        val latest = assertNotNull(errors.first()).exitOnLoadFailure(load) { exits++ }
        latest.dismiss()
        latest.dismiss()
        assertEquals(1, exits)
        action.execute { error("action") }
        runCurrent()
        assertNotNull(errors.first()).exitOnLoadFailure(load) { exits++ }.dismiss()
        assertNull(errors.first())
        assertEquals(1, exits)
    }

    @Test
    fun theVisibleErrorCanStartOneRetryAndCannotClearItsResult() = runTest {
        val lce = MutableLce<Int>(backgroundScope)
        val retryResult = CompletableDeferred<Int>()
        var attempts = 0
        lce.execute {
            attempts += 1
            if (attempts == 1) error("first attempt")
            retryResult.await()
        }
        runCurrent()
        val firstError = assertNotNull(lce.state.value.error)
        firstError.restart()
        runCurrent()
        assertTrue(lce.state.value.loading)
        assertEquals(2, attempts)

        firstError.restart()
        runCurrent()
        assertEquals(2, attempts)
        retryResult.complete(42)
        runCurrent()

        firstError.dismiss()
        assertEquals(42, lce.state.value.success)
        assertFalse(lce.state.value.loading)
    }

    @Test
    fun anOlderCancellationCannotClearNewerLoading() = runTest {
        val lce = MutableLce<Int>(backgroundScope)
        val cleanup = CompletableDeferred<Unit>()
        val result = CompletableDeferred<Int>()
        lce.execute {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { cleanup.await() }
            }
        }
        runCurrent()
        lce.execute { result.await() }
        runCurrent()

        cleanup.complete(Unit)
        runCurrent()
        assertTrue(lce.state.value.loading)
        assertNull(lce.state.value.error)
        result.complete(42)
        runCurrent()
        assertEquals(42, lce.state.value.success)
    }

    @Test
    fun oldActionsLeaveTheNewErrorAndDismissedErrorsCannotRestart() = runTest {
        val lce = MutableLce<Unit>(backgroundScope)
        var attempts = 0
        lce.execute {
            attempts += 1
            error("attempt failed")
        }
        runCurrent()
        val firstError = assertNotNull(lce.state.value.error)
        firstError.restart()
        runCurrent()
        val secondError = assertNotNull(lce.state.value.error)

        firstError.dismiss()
        firstError.restart()
        runCurrent()
        assertSame(secondError, lce.state.value.error)
        assertEquals(2, attempts)

        secondError.dismiss()
        secondError.restart()
        runCurrent()
        assertNull(lce.state.value.error)
        assertEquals(2, attempts)
    }
}
