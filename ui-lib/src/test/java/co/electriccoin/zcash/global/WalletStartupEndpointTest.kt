package co.electriccoin.zcash.global

import cash.z.ecc.android.sdk.WalletInitMode
import cash.z.ecc.android.sdk.model.PersistableWallet
import cash.z.ecc.android.sdk.model.SeedPhrase
import cash.z.ecc.android.sdk.model.ZcashNetwork
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.ui.common.provider.LightWalletEndpointProvider
import co.electriccoin.zcash.ui.common.provider.WalletSdkRead
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class WalletStartupEndpointTest {
    @Test
    fun retiredHostNeverReachesTheSdkAndPersistenceKeepsTheSameEffectiveInput() = runTest {
        val retired = LightWalletEndpoint("JP.ZEC.STARDUST.REST.", 443, true)
        val replacement = LightWalletEndpoint("zec.rocks", 443, true)
        val manual = LightWalletEndpoint("wallet.example", 9067, true)
        val endpoints = mockk<LightWalletEndpointProvider> {
            every { getDecommissionedHosts() } returns setOf("jp.zec.stardust.rest")
            every { getDefaultEndpoint() } returns replacement
        }
        val original = PersistableWallet(
            network = ZcashNetwork.Mainnet,
            endpoint = retired,
            birthday = null,
            seedPhrase = SeedPhrase(List(SeedPhrase.SEED_PHRASE_SIZE) { "abandon" }),
            walletInitMode = WalletInitMode.ExistingWallet,
        )
        val updated = original.copy(endpoint = replacement)
        val custom = original.copy(endpoint = manual)
        val missing = WalletSdkRead(1, null)
        val reads = flowOf(missing, WalletSdkRead(1, original), WalletSdkRead(1, updated), WalletSdkRead(1, custom))

        assertEquals(
            listOf(missing, WalletSdkRead(1, updated), WalletSdkRead(1, custom)),
            reads.replaceRetiredWalletEndpoints(endpoints).toList(),
        )
    }
}
