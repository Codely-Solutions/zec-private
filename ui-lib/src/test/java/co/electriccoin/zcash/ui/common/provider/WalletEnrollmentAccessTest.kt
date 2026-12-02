package co.electriccoin.zcash.ui.common.provider

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.WalletCoordinator
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.fail

class WalletEnrollmentAccessTest {
    private val original = mockk<Synchronizer>()
    private val replacement = mockk<Synchronizer>()
    private val current = MutableStateFlow<Synchronizer?>(original)
    private var rebuilding: Synchronizer? = null
    private val transport = WalletTransportAccess()
    private val enrollment = WalletEnrollmentAccess(
        WalletWriteAccess(),
        mockk<WalletCoordinator> { every { synchronizer } returns current },
        transport,
        mockk<SynchronizerProvider> {
            every { isCurrentEngine(any()) } answers {
                val engine = firstArg<Synchronizer>()
                engine === current.value && engine !== rebuilding
            }
        },
    )
    private val owner = checkNotNull(enrollment.capture())

    @Test
    fun enrollmentRefusesAStillPublishedEngineThatTheEndpointChangeRetired() = runTest {
        transport.retire(original)
        assertFailsWith<IllegalStateException> {
            enrollment.complete(owner) { fail("The retired engine must not be used") }
        }
        assertSame(original, current.value)
        current.value = replacement
        assertSame(replacement, enrollment.complete(owner) { it })
    }

    @Test
    fun enrollmentRefusesAnEngineMarkedForManualRebuild() = runTest {
        rebuilding = original
        var called = false
        assertFailsWith<IllegalStateException> { enrollment.complete(owner) { called = true } }
        assertFalse(called)
        current.value = replacement
        assertSame(replacement, enrollment.complete(owner) { it })
    }

    @Test
    fun rebuildEnrollmentDefersWhileRetainedBroadcastAllowsBindingOnlyEnrollment() = runTest {
        val drained = transport.whileOperating { it.retainUntilDrain() }
        try {
            assertFailsWith<WalletEnrollmentBusyException> {
                enrollment.completeForRebuild(owner) { fail("An active broadcast still owns the engine") }
            }
            assertSame(original, enrollment.complete(owner) { it })
        } finally {
            drained()
        }
        assertSame(original, enrollment.completeForRebuild(owner) { it })
    }

    @Test
    fun anEnteredEnrollmentKeepsItsEndpointUntilItFinishes() = runTest {
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val running = async {
            enrollment.complete(owner) {
                entered.complete(Unit)
                finish.await()
            }
        }
        entered.await()
        assertNull(transport.ifIdleSwitch { true })
        finish.complete(Unit)
        running.await()
        assertEquals(true, transport.ifIdleSwitch { true })
    }
}
