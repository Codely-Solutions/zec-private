@file:OptIn(ExperimentalSerializationApi::class)

package co.electriccoin.zcash.ui.common.model.metadata

import androidx.compose.ui.graphics.Color
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.near.canonicalNearAssetId
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.serialization.BigDecimalSerializer
import co.electriccoin.zcash.ui.common.serialization.ColorSerializer
import co.electriccoin.zcash.ui.common.serialization.InstantSerializer
import co.electriccoin.zcash.ui.common.serialization.METADATA_SERIALIZATION_V3
import co.electriccoin.zcash.ui.common.serialization.SwapStatusSerializer
import co.electriccoin.zcash.ui.common.serialization.ZatoshiSerializer
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonIgnoreUnknownKeys
import java.math.BigDecimal
import java.time.Instant

@JsonIgnoreUnknownKeys
@Serializable
data class MetadataV3(
    @SerialName("version")
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val version: Int = METADATA_SERIALIZATION_V3,
    @SerialName("lastUpdated")
    @Serializable(InstantSerializer::class)
    val lastUpdated: Instant,
    @SerialName("accountMetadata")
    val accountMetadata: AccountMetadataV3,
    // Local read evidence. Never serialize a file-system failure into the wallet record.
    @Transient val access: MetadataAccess = MetadataAccess.COMPLETE,
) {
    val incompleteRead get() = access != MetadataAccess.COMPLETE
    val isWritable get() = access != MetadataAccess.READ_ONLY
}

// A damaged sibling file leaves the canonical file writable but may hide a past deposit.
enum class MetadataAccess { COMPLETE, PARTIAL, RETRYABLE, READ_ONLY }

@JsonIgnoreUnknownKeys
@Serializable
data class AccountMetadataV3(
    @SerialName("bookmarked")
    val bookmarked: List<BookmarkMetadataV3>,
    @SerialName("read")
    val read: List<String>,
    @SerialName("annotations")
    val annotations: List<AnnotationMetadataV3>,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    @SerialName("swaps")
    val swaps: SwapsMetadataV3 = SwapsMetadataV3(swapIds = emptyList(), lastUsedAssetHistory = emptySet()),
    @SerialName("appearance")
    val appearance: AccountAppearanceMetadataV3? = null,
)

/**
 * How the account looks: [color] is its icon colour, stored as `#RRGGBB` in sRGB. A legacy
 * `#RRGGBBAA` value is still read, with its alpha ignored.
 */
@JsonIgnoreUnknownKeys
@Serializable
data class AccountAppearanceMetadataV3(
    @SerialName("color")
    @Serializable(ColorSerializer::class)
    val color: Color,
    @SerialName("lastUpdated")
    @Serializable(InstantSerializer::class)
    val lastUpdated: Instant,
)

@JsonIgnoreUnknownKeys
@Serializable
data class BookmarkMetadataV3(
    @SerialName("txId")
    val txId: String,
    @SerialName("lastUpdated")
    @Serializable(InstantSerializer::class)
    val lastUpdated: Instant,
    @SerialName("isBookmarked")
    val isBookmarked: Boolean
)

@JsonIgnoreUnknownKeys
@Serializable
data class AnnotationMetadataV3(
    @SerialName("txId")
    val txId: String,
    @SerialName("content")
    val content: String?,
    @SerialName("lastUpdated")
    @Serializable(InstantSerializer::class)
    val lastUpdated: Instant,
)

@JsonIgnoreUnknownKeys
@Serializable
data class SwapsMetadataV3(
    @SerialName("swapIds")
    val swapIds: List<SwapMetadataV3>,
    @SerialName("lastUsedAssetHistory")
    val lastUsedAssetHistory: Set<String>
)

@JsonIgnoreUnknownKeys
@Serializable
data class ApprovedSwapAsset(
    val providerId: String,
    val decimals: Int,
    val contract: String?,
) {
    internal fun matches(asset: SwapAsset): Boolean =
        canonicalNearAssetId(providerId) == canonicalNearAssetId(asset.assetId) &&
            decimals == asset.decimals && contract == asset.contractAddress
}

@JsonIgnoreUnknownKeys
@Serializable
data class SwapMetadataV3(
    @SerialName("depositAddress")
    val depositAddress: String,
    @SerialName("provider")
    val provider: String,
    @SerialName("totalFees")
    @Serializable(ZatoshiSerializer::class)
    val totalFees: Zatoshi,
    @SerialName("totalFeesUsd")
    @Serializable(BigDecimalSerializer::class)
    val totalFeesUsdInternal: BigDecimal? = null,
    @SerialName("totalUSDFees")
    @Serializable(BigDecimalSerializer::class)
    val totalUSDFeesInternal: BigDecimal? = null,
    @SerialName("lastUpdated")
    @Serializable(InstantSerializer::class)
    val lastUpdated: Instant,
    @SerialName("fromAsset")
    @Serializable(MetadataSimpleSwapAssetV3Serializer::class)
    val fromAsset: MetadataSimpleSwapAssetV3,
    @SerialName("toAsset")
    @Serializable(MetadataSimpleSwapAssetV3Serializer::class)
    val toAsset: MetadataSimpleSwapAssetV3,
    @SerialName("exactInput")
    val exactInput: Boolean?,
    @Serializable(SwapStatusSerializer::class)
    @SerialName("status")
    val status: SwapStatus?,
    @Serializable(BigDecimalSerializer::class)
    @SerialName("amountOutFormatted")
    val amountOutFormatted: BigDecimal?,
    @Serializable(BigDecimalSerializer::class)
    val refund: BigDecimal? = null,
    val fundingReservation: String? = null,
    @Serializable(BigDecimalSerializer::class)
    val approvedOutput: BigDecimal? = null,
    val approvedRecipientHash: String? = null,
    // Older clients recorded provider success without checking the executed output.
    val outputVerified: Boolean = false,
    val payoutUnconfirmed: Boolean = false,
    val fundingNotSubmitted: Boolean = false,
    // Captured at approval. A later provider response can report a longer address lifetime.
    val originalDepositDeadlineMillis: Long? = null,
    @Serializable(BigDecimalSerializer::class)
    val originalMinimumDeposit: BigDecimal? = null,
    val approvedRefundHash: String? = null,
    val approvedOrigin: ApprovedSwapAsset? = null,
    val approvedDestination: ApprovedSwapAsset? = null,
    // Keep provider precision. lastUpdated belongs to the original quote and metadata merge.
    val providerUpdate: String? = null,
    val reportedIdHashes: List<String> = emptyList(),
    val refundAddressConflict: Boolean = false,
) {
    @Transient
    val totalFeesUsd: BigDecimal = checkNotNull(totalFeesUsdInternal ?: totalUSDFeesInternal)

    internal val lastDatedReport: Instant?
        get() = try {
            providerUpdate?.let(Instant::parse)
        } catch (_: java.time.format.DateTimeParseException) {
            null
        }

    internal fun newerThan(incoming: Instant?): Boolean =
        incoming != null && lastDatedReport?.isAfter(incoming) == true

    // Fresh exact-output reports can correct older clients' unverified Paid label.
    internal fun blocksStaleReport(next: SwapStatus, mode: SwapMode, unconfirmed: Boolean): Boolean {
        // A parallel poll cannot resolve a disputed payout without a payment or refund.
        if (next.isSettlement) return false
        val uncheckedPayment = status == SwapStatus.SUCCESS && exactInput == false && !outputVerified
        val correction = next == SwapStatus.PROCESSING || next.isTerminal
        return when {
            payoutUnconfirmed && status == SwapStatus.PROCESSING -> !unconfirmed
            status?.isSettlement == true -> !uncheckedPayment || !correction || mode != SwapMode.EXACT_OUTPUT
            else -> false
        }
    }
}

data class MetadataSimpleSwapAssetV3(
    val token: String,
    val chain: String
)
