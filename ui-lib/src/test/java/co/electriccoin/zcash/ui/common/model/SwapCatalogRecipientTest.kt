package co.electriccoin.zcash.ui.common.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SwapCatalogRecipientTest {
    @Test
    fun everySelectedAssetUsesItsNetworkWithoutInferringATokenFromRawSyntax() {
        for (asset in SwapCatalogTestFixture.assets) {
            val address = SwapCatalogTestFixture.address(asset.chainTicker)
            val result = validateSwapRecipient(address, asset.chainTicker, asset.tokenTicker)

            assertTrue(result.isValid, asset.assetId)
            assertEquals(
                RecipientAddressPolicy.normalize(address, asset.chainTicker), result.input?.address, asset.assetId
            )
            assertNull(result.input?.network, asset.assetId)
            assertNull(result.input?.asset, asset.assetId)
        }
    }

    @Test
    fun contactNetworkMismatchBlocksEveryAssetUntilCorrected() {
        for (asset in SwapCatalogTestFixture.assets) {
            val address = SwapCatalogTestFixture.address(asset.chainTicker)
            val otherNetwork = if (asset.chainTicker == "eth") "base" else "eth"
            val invalid = validateSwapRecipient(address, asset.chainTicker, asset.tokenTicker, otherNetwork)
            val corrected = validateSwapRecipient(address, asset.chainTicker, asset.tokenTicker, asset.chainTicker)

            assertFalse(invalid.isValid, asset.assetId)
            assertEquals(SwapRecipientError.NETWORK, invalid.error, asset.assetId)
            assertTrue(corrected.isValid, asset.assetId)
            assertEquals(
                RecipientAddressPolicy.normalize(address, asset.chainTicker), corrected.input?.address, asset.assetId
            )
        }
    }

    @Test
    fun invalidRawAddressBlocksEveryCatalogCombination() {
        for (asset in SwapCatalogTestFixture.assets) {
            val result = validateSwapRecipient("!invalid-address", asset.chainTicker, asset.tokenTicker)
            assertFalse(result.isValid, asset.assetId)
            assertEquals(SwapRecipientError.ADDRESS, result.error, asset.assetId)
        }
    }

    @Test
    fun ethereumLinksWithoutChainIdsStayOnEvmNetworksAndUseTheSelectedNativeAsset() {
        val address = "0x" + "1".repeat(40)
        val uri = "ethereum:$address"
        for (ticker in listOf("sui", "near")) {
            assertEquals(SwapRecipientError.NETWORK, validateSwapRecipient(uri, ticker).error)
            assertEquals(null, validateSwapRecipient(address, ticker).error)
        }
        assertEquals("base", validateSwapRecipient(uri, "BASE", "ETH").input?.network)
        assertEquals("bnb", validateSwapRecipient(uri, "bsc", "BNB").input?.asset)
        assertEquals(SwapRecipientError.ASSET, validateSwapRecipient(uri, "bsc", "ETH").error)
    }

    @Test
    fun explicitEthereumQrNetworkCannotBeReinterpretedForAnotherSelectedNetwork() {
        val uri = "ethereum:${SwapCatalogTestFixture.address("eth")}@1"
        for (asset in SwapCatalogTestFixture.assets.filter { it.chainTicker != "eth" }) {
            val result = validateSwapRecipient(uri, asset.chainTicker, asset.tokenTicker)
            assertFalse(result.isValid, asset.assetId)
            assertEquals(SwapRecipientError.NETWORK, result.error, asset.assetId)
        }
    }
}
