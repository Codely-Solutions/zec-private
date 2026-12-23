package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.TransactionNoteOwner

class MarkTxMemoAsReadUseCase(
    private val metadataRepository: MetadataRepository
) {
    suspend operator fun invoke(txId: String, owner: TransactionNoteOwner) {
        metadataRepository.markTxMemoAsRead(txId, owner)
    }
}
