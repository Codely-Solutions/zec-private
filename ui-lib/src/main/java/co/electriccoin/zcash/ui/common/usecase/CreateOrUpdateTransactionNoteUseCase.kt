package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class CreateOrUpdateTransactionNoteUseCase(
    private val metadataRepository: MetadataRepository,
    private val showError: ShowErrorUseCase
) {
    /**
     * Returns the acknowledgement for this account-bound write.
     */
    @Suppress("TooGenericExceptionCaught")
    suspend operator fun invoke(
        txId: String,
        note: String,
        accountUuid: AccountUuid,
        token: Long,
        expected: String?,
        isStillDisplayed: () -> Boolean,
    ): Boolean {
        val isSaved = try {
            metadataRepository.createOrUpdateTxNote(txId, note.trim(), accountUuid, token, expected)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        currentCoroutineContext().ensureActive()
        if (!isSaved && isStillDisplayed()) showError(stringRes(R.string.transaction_note_write_failed))
        return isSaved
    }
}
