package co.electriccoin.zcash.ui.screen.transactiondetail

import cash.z.ecc.android.sdk.model.TransactionOutput
import cash.z.ecc.android.sdk.model.TransactionPool
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import io.mockk.every
import io.mockk.mockk
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.ZcashShieldedSwapAddress
import co.electriccoin.zcash.ui.common.model.ZcashTransparentSwapAddress
import co.electriccoin.zcash.ui.design.util.imageRes
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The swap quote icon helpers resolve a ZEC asset to the dedicated ZEC artwork — the round token icon
 * and the shielded/transparent chain icon — and fall back to the asset's own token/chain icons for any
 * other asset. ZEC detection is via the `isZCashAsset` extension.
 */
class SwapAssetIconTest {
    private val zec = SwapAssetTestFixture.zecAsset()
    private val generic = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc")

    @Test
    fun receiptDoesNotInferShieldingFromAMemoCapableAddress() {
        val mixed = ZcashShieldedSwapAddress("mixed")
        val public = ZcashTransparentSwapAddress("transparent")
        val transparent = TransactionOutput(TransactionPool.TRANSPARENT)
        val shielded = TransactionOutput(TransactionPool.IRONWOOD)
        val details = mockk<cash.z.ecc.android.sdk.model.TransactionOverview> { every { minedHeight } returns null }
        val funding = mockk<SendTransaction.Success> {
            every { overview } returns details
            every { transactionOutputs } returns emptyList()
        }
        assertEquals(null, zec.fundingIcon(mixed, null))
        assertEquals(null, zec.fundingIcon(mixed, funding))
        every { funding.transactionOutputs } returns listOf(transparent)
        assertEquals(zec.swapQuoteChainIcon(public), zec.fundingIcon(mixed, funding))
        every { funding.transactionOutputs } returns listOf(transparent, shielded)
        assertEquals(null, zec.fundingIcon(mixed, funding))
        every { funding.transactionOutputs } returns listOf(shielded)
        assertEquals(zec.swapQuoteChainIcon(mixed), zec.fundingIcon(mixed, funding))
        every { details.minedHeight } returns cash.z.ecc.android.sdk.model.BlockHeight.new(100L)
        every { details.raw } returns null
        assertEquals(null, zec.fundingIcon(mixed, funding))
        assertEquals(zec.swapQuoteChainIcon(public), zec.fundingIcon(public, null))
        assertEquals(generic.chainIcon, generic.fundingIcon(mixed, null))
    }

    @Test
    fun `zec asset uses the dedicated round ZEC token icon`() {
        assertEquals(imageRes(R.drawable.ic_zec_round_full), zec.swapQuoteTokenIcon())
    }

    @Test
    fun `non-zec asset uses its own token icon`() {
        assertEquals(generic.tokenIcon, generic.swapQuoteTokenIcon())
    }

    @Test
    fun `zec asset uses the shielded chain icon when shielded`() {
        assertEquals(
            imageRes(co.electriccoin.zcash.ui.design.R.drawable.ic_zec_shielded),
            zec.swapQuoteChainIcon(ZcashShieldedSwapAddress("private"))
        )
    }

    @Test
    fun `zec asset uses the transparent chain icon when not shielded`() {
        assertEquals(
            imageRes(co.electriccoin.zcash.ui.design.R.drawable.ic_zec_unshielded),
            zec.swapQuoteChainIcon(ZcashTransparentSwapAddress("public"))
        )
    }

    @Test
    fun `non-zec asset uses its own chain icon regardless of shielding`() {
        assertEquals(generic.chainIcon, generic.swapQuoteChainIcon(ZcashShieldedSwapAddress("private")))
        assertEquals(generic.chainIcon, generic.swapQuoteChainIcon(ZcashTransparentSwapAddress("public")))
    }
}
