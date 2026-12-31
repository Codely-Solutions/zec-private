package co.electriccoin.zcash.ui.common.model

import co.electriccoin.zcash.ui.common.model.near.NearSwapAsset
import co.electriccoin.zcash.ui.common.provider.BlockchainProvider
import co.electriccoin.zcash.ui.common.provider.SimpleSwapAssetProviderImpl
import co.electriccoin.zcash.ui.common.provider.TokenIconProvider
import co.electriccoin.zcash.ui.common.provider.TokenNameProvider
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.math.BigInteger
import java.security.MessageDigest

/** Frozen selectable asset identities. Prices and display resources are synthetic. */
object SwapCatalogTestFixture {
    private const val EVM_ADDRESS = "0x52908400098527886E0F7030069857D2E4169EE7"
    private const val BASE58 = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"

    // Reuse the published vectors and synthetic, keyless payloads in RecipientAddressPolicyTest.
    fun address(network: String): String = when (network) {
        "arb", "avax", "base", "bsc", "eth", "pol" -> EVM_ADDRESS
        "btc" -> "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"
        "bch" -> "qpm2qsznhks23z7629mms6s4cwef74vcwvy22gdx6a"
        "sol" -> "11111111111111111111111111111111"
        "sui" -> "0x2"
        "near" -> "alice.near"
        "xrp" -> "rHb9CJAWyB4rj91VRWn96DkukG4bwdtyTh"
        "ltc", "dash", "tron", "zec" -> encodedAddress(network)
        else -> error("Add a public recipient-format fixture for $network")
    }

    @Suppress("MagicNumber")
    private fun encodedAddress(network: String): String {
        val prefix = when (network) {
            "ltc" -> byteArrayOf(48)
            "dash" -> byteArrayOf(76)
            "tron" -> byteArrayOf(65)
            "zec" -> byteArrayOf(0x1c, 0xb8.toByte())
            else -> error(network)
        }
        val payload = prefix + ByteArray(20) { 7 }
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = payload + digest.digest(digest.digest(payload)).take(4).toByteArray()
        var number = BigInteger(1, bytes)
        val result = StringBuilder()
        while (number > BigInteger.ZERO) {
            val division = number.divideAndRemainder(BigInteger.valueOf(58))
            result.append(BASE58[division[1].toInt()])
            number = division[0]
        }
        return result.reverse().toString()
    }

    val blockchains: BlockchainProvider = object : BlockchainProvider {
        override fun getBlockchain(ticker: String) =
            SwapBlockchain(
                chainTicker = ticker,
                chainName = stringRes(ticker),
                chainIcon = imageRes(drawableId("chain:$ticker")),
            )

        override fun getZcashBlockchain() = getBlockchain(ZEC_TICKER)
    }

    val tokenIcons: TokenIconProvider = object : TokenIconProvider {
        override fun getIcon(ticker: String) = imageRes(drawableId("token:$ticker"))
    }

    val tokenNames: TokenNameProvider = object : TokenNameProvider {
        override fun getName(ticker: String) = stringRes(ticker)
    }

    private val simpleAssets = SimpleSwapAssetProviderImpl(tokenIcons, tokenNames, blockchains)

    val assets: List<NearSwapAsset> by lazy {
        val catalog = checkNotNull(javaClass.getResourceAsStream("/swap-catalog.json"))
            .bufferedReader()
            .use { it.readText() }
        Json.decodeFromString<List<AssetEntry>>(catalog).map { entry ->
            NearSwapAsset(
                tokenTicker = entry.symbol,
                tokenName = tokenNames.getName(entry.symbol),
                tokenIcon = tokenIcons.getIcon(entry.symbol),
                usdPrice = BigDecimal.ONE,
                assetId = entry.assetId,
                decimals = entry.decimals,
                blockchain = blockchains.getBlockchain(entry.blockchain),
                contractAddress = entry.contractAddress,
            )
        }
    }

    val nativeZec: NearSwapAsset by lazy { assets.single { it.isZCashAsset } }
    val externalAssets: List<NearSwapAsset> by lazy { assets.filter { it != nativeZec } }

    fun simple(asset: SwapAsset): SimpleSwapAsset = simpleAssets.get(asset.tokenTicker, asset.chainTicker)

    private fun drawableId(key: String): Int = (key.hashCode() and Int.MAX_VALUE).coerceAtLeast(1)

    @Serializable
    private data class AssetEntry(
        val assetId: String,
        val symbol: String,
        val blockchain: String,
        val decimals: Int,
        val contractAddress: String?,
    )
}
