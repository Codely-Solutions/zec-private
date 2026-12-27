package co.electriccoin.zcash.ui.common.model.migration

import cash.z.ecc.android.sdk.AttentionReason
import kotlin.time.Instant

/**
 * UI-facing classification of [AttentionReason], mirroring the SDK's own two distinct causes for a
 * [cash.z.ecc.android.sdk.MigrationState.RequiresAttention] state — see design spec §6.2 (Migration
 * Plan Update) vs §6.3 (Transfer(s) Expired). Screens/the home banner must key their copy off this,
 * never collapse both causes into one generic "invalid" message again.
 *
 * [AttentionReason.SyncRequiredBeforeNext] is intentionally out of scope here — nothing in the app
 * surfaces that reason today (see [cash.z.ecc.android.sdk.OrchardMigrationSdk.isSyncBlocked]'s own
 * sync/broadcast decoupling, which already covers the real case that reason would otherwise be
 * for) — callers that only care about the two attention screens should filter on the reason type
 * before ever calling [toUiKind].
 */
enum class MigrationAttentionKind { PLAN_UPDATE, TRANSFER_EXPIRED }

fun AttentionReason.toUiKind(): MigrationAttentionKind =
    when (this) {
        is AttentionReason.InvalidTransfer -> MigrationAttentionKind.PLAN_UPDATE
        AttentionReason.TransferExpired -> MigrationAttentionKind.TRANSFER_EXPIRED
        AttentionReason.SyncRequiredBeforeNext -> MigrationAttentionKind.TRANSFER_EXPIRED
    }

/**
 * The specific zero-based "Transfer N" indices this [AttentionReason] concerns, read from the live
 * [LiveMigrationSnapshot] (engine-derived — the display index and the stable engine id live on the
 * same row, so no id↔index correlation against a cache is needed anymore).
 *
 * For [AttentionReason.InvalidTransfer], this is exactly the one transfer the SDK named — empty if
 * the snapshot has no transfer with that id.
 *
 * Expiry can be reported without a crossing ID. Labels are optional and never gate recovery.
 */
fun AttentionReason.affectedTransferIndices(snapshot: LiveMigrationSnapshot, now: Instant): List<Int> =
    when (this) {
        is AttentionReason.InvalidTransfer -> {
            snapshot.transfers.filter { it.id == transferId }.map { it.index }
        }

        AttentionReason.TransferExpired -> {
            snapshot.transfers.filter { transfer ->
                !transfer.isSent && (transfer.blocker == MigrationTransferBlocker.EXPIRED ||
                    (transfer.expiryAt != null && transfer.expiryAt <= now))
            }.map { it.index }
        }

        AttentionReason.SyncRequiredBeforeNext -> {
            emptyList()
        }
    }

/** Convert zero-based indices to display numbers without including unaffected transfers in gaps. */
fun List<Int>.toMigrationRangeText(): String? {
    if (isEmpty()) return null
    val indices = distinct().sorted()
    val ranges = mutableListOf<String>()
    var start = indices.first()
    for ((position, index) in indices.withIndex()) {
        val next = indices.getOrNull(position + 1)
        if (next == index + 1) continue
        ranges.add(if (start == index) "${index + 1}" else "${start + 1}–${index + 1}")
        if (next != null) start = next
    }
    return ranges.joinToString(", ")
}
