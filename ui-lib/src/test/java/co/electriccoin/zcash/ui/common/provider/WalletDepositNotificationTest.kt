package co.electriccoin.zcash.ui.common.provider

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WalletDepositNotificationTest {
    @Test
    fun resetRevokesNewSendsAndDrainsAnAlreadyAdmittedCallAfterCallerCancellation() = runTest {
        val wallet = WalletWriteAccess()
        val owner = SwapDepositNotificationOwner(wallet, wallet.token())
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val notification = launch {
            owner.sendWhileCurrent {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        notification.cancel()

        val reset = async { wallet.beginReset() }
        runCurrent()
        assertFalse(owner.permits())
        assertFalse(reset.isCompleted)
        val late = async { owner.sendWhileCurrent { error("Retired notification must stay local") } }

        release.complete(Unit)
        notification.join()
        reset.await()
        assertFalse(late.await())
        wallet.finishReset()
        assertFalse(owner.permits())
    }

    @Test
    fun aStalledNotificationReleasesTheResetDrainWhenItsBudgetExpires() = runTest {
        val wallet = WalletWriteAccess()
        val owner = SwapDepositNotificationOwner(wallet, wallet.token())
        val entered = CompletableDeferred<Unit>()
        val notification = async {
            runCatching {
                owner.sendWhileCurrent {
                    entered.complete(Unit)
                    awaitCancellation()
                }
            }
        }
        entered.await()
        val reset = async { wallet.beginReset() }
        runCurrent()
        assertFalse(reset.isCompleted)

        advanceTimeBy(8_000)
        runCurrent()
        assertIs<IllegalStateException>(notification.await().exceptionOrNull())
        assertTrue(reset.isCompleted)
        reset.await()
    }

    @Test
    fun resetWaitsForTheClientDrainAfterThePostBudgetExpires() = runTest {
        val wallet = WalletWriteAccess()
        val owner = SwapDepositNotificationOwner(wallet, wallet.token())
        val closing = CompletableDeferred<Unit>()
        val drained = CompletableDeferred<Unit>()
        val notification = async {
            runCatching {
                owner.sendWhileCurrent(drain = {
                    closing.complete(Unit)
                    drained.await()
                }) { awaitCancellation() }
            }
        }
        runCurrent()
        val reset = async { wallet.beginReset() }

        advanceTimeBy(8_000)
        runCurrent()
        assertTrue(closing.isCompleted)
        assertFalse(reset.isCompleted)
        assertFalse(owner.permits())

        drained.complete(Unit)
        assertIs<IllegalStateException>(notification.await().exceptionOrNull())
        reset.await()
    }

    @Test
    fun replacementWaitsForThePreviouslyAdmittedNotification() = runTest {
        val wallet = WalletWriteAccess()
        val owner = SwapDepositNotificationOwner(wallet, wallet.token())
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val notification = async {
            owner.sendWhileCurrent {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        val replace = async { wallet.replaceWallet {} }
        runCurrent()
        assertFalse(replace.isCompleted)

        release.complete(Unit)
        assertTrue(notification.await())
        replace.await()
        assertFalse(owner.sendWhileCurrent { error("Replaced notification must stay local") })
        assertTrue(SwapDepositNotificationOwner(wallet, wallet.token()).sendWhileCurrent {})
    }
}
