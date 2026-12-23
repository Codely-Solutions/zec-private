package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.TransactionNoteOwner

class FlipTransactionBookmarkUseCase(
    private val metadataRepository: MetadataRepository,
    private val showError: ShowErrorUseCase
) {
    /**
     * Returns whether the bookmark change was saved, showing the generic error when it was not.
     */
    suspend operator fun invoke(txId: String, owner: TransactionNoteOwner): Boolean =
        metadataRepository.flipTxBookmark(txId, owner).also { isSaved ->
            if (!isSaved) showError()
        }
}
