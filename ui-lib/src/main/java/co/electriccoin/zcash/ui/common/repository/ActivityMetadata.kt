package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.model.metadata.AccountMetadataV3
import co.electriccoin.zcash.ui.common.provider.SimpleSwapAssetProvider

/** One selected account per list. Preserve the first match used by individual transaction details. */
class ActivityMetadata internal constructor(
    val owner: TransactionNoteOwner,
    data: AccountMetadataV3,
    assets: SimpleSwapAssetProvider,
    val retryHistory: (() -> Unit)?,
) {
    val swaps = data.swaps.swapIds.map { it.toBusinessObject(assets) }
    private val deposits = swaps.asReversed().associateBy { it.depositAddress }
    private val bookmarks = data.bookmarked.asReversed().associateBy { it.txId }
    private val read = data.read.toHashSet()
    private val notes = data.annotations.asReversed().associateBy { it.txId }

    internal fun lookup(transaction: Transaction): TransactionMetadata {
        require(transaction.accountUuid == owner.accountUuid)
        val id = transaction.id.txIdString()
        return TransactionMetadata(
            isBookmarked = bookmarks[id]?.isBookmarked == true,
            isRead = id in read,
            note = notes[id]?.content,
            swapMetadata = transaction.recipient?.let(deposits::get),
            noteOwner = owner,
        )
    }
}
