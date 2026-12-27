package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.PersistableWallet
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertSame

class RelayBenchmarkTest {
    @Test
    fun onlyABundledWalletCanExposeTheBenchmarkEngine() = runTest {
        val engine = mockk<Synchronizer>()
        val wallet = MutableStateFlow<PersistableWallet?>(null)
        val bundled = LightWalletEndpoint("zec.rocks", 443, true)
        val engines = benchmarkEngines(MutableStateFlow(engine), wallet, listOf(bundled))
        assertNull(engines.first())
        wallet.value = mockk { every { endpoint } returns bundled }
        assertSame(engine, engines.first())
        wallet.value = mockk { every { endpoint } returns LightWalletEndpoint("custom.example", 443, true) }
        assertNull(engines.first())
        wallet.value = mockk { every { endpoint } returns bundled }
        assertSame(engine, engines.first())
        wallet.value = mockk {
            every { endpoint } returns LightWalletEndpoint("ohttp.zec-private.invalid", 443, true)
        }
        assertNull(engines.first())
    }
}
