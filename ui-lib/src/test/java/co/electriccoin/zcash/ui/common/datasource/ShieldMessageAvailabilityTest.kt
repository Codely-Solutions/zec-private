package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.common.model.WalletAccount
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShieldMessageAvailabilityTest {
    @Test
    fun suppressionFollowsOnlyWalletsThatStartedShieldingUntilNextForeground() = runBlocking {
        val first = AccountUuid.new(ByteArray(16) { 1 })
        val second = AccountUuid.new(ByteArray(16) { 2 })
        val ready = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val foreground = flow {
            emit(true)
            ready.complete(Unit)
            resume.await()
            emit(false)
            emit(true)
        }
        val source = MessageAvailabilityDataSourceImpl(mockk { every { isInForeground } returns foreground })
        fun start(id: AccountUuid) {
            source.onShieldingInitiated(mockk<WalletAccount> { every { sdkAccount } returns Account.new(id) })
        }
        try {
            withTimeout(5000L) {
                ready.await()
                start(first)
                assertFalse(source.canShowShieldMessage(first).first())
                assertTrue(source.canShowShieldMessage(second).first())
                start(second)
                assertFalse(source.canShowShieldMessage(first).first())
                assertFalse(source.canShowShieldMessage(second).first())
                resume.complete(Unit)
                source.canShowShieldMessage(first).first { it }
                assertTrue(source.canShowShieldMessage(second).first())
            }
        } finally {
            resume.complete(Unit)
        }
    }
}
