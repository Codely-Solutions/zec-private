package co.electriccoin.zcash.ui.common.model

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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

    @Test
    fun groupedFailureSurvivesRemountAndAnIdleOrSuccessfulSibling() = runTest {
        val first = MutableLce<Unit>(backgroundScope)
        val second = MutableLce<String>(backgroundScope)
        val source = groupLce(first, second)
        first.execute { error("failed estimate") }
        runCurrent()
        val expected = assertNotNull(first.state.value.error).cause

        val errors = mutableListOf<LceContent.Error?>()
        val initial = backgroundScope.launch { source.error.collect { errors.add(it) } }
        runCurrent()
        assertSame(expected, errors.last()?.cause)
        initial.cancel()

        errors.clear()
        backgroundScope.launch { source.error.collect { errors.add(it) } }
        runCurrent()
        assertSame(expected, errors.last()?.cause)
        second.execute { "success" }
        runCurrent()
        assertSame(expected, errors.last()?.cause)
    }

    @Test
    fun groupedActionsApplyOnlyToTheSelectedFailure() = runTest {
        val first = MutableLce<Unit>(backgroundScope)
        val second = MutableLce<Unit>(backgroundScope)
        val source = groupLce(first, second)
        val errors = mutableListOf<LceContent.Error?>()
        backgroundScope.launch { source.error.collect { errors.add(it) } }
        var secondAttempts = 0
        second.execute {
            secondAttempts++
            if (secondAttempts == 1) error("failed confirmation")
        }
        runCurrent()
        val outgoing = assertNotNull(errors.last())
        first.execute { error("failed load") }
        runCurrent()
        val selected = assertNotNull(errors.last())
        assertSame(first.state.value.error?.cause, selected.cause)

        outgoing.restart()
        outgoing.dismiss()
        runCurrent()
        assertNotNull(second.state.value.error)
        assertEquals(1, secondAttempts)
        selected.dismiss()
        runCurrent()
        val visible = assertNotNull(errors.last())
        assertSame(second.state.value.error?.cause, visible.cause)
        visible.restart()
        runCurrent()
        assertEquals(2, secondAttempts)
        assertNull(errors.last())
    }
}
