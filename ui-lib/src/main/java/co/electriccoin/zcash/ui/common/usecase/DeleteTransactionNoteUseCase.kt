package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class DeleteTransactionNoteUseCase(
    private val metadataRepository: MetadataRepository,
    private val showError: ShowErrorUseCase
) {
    /**
     * Returns the acknowledgement for this account-bound write.
     */
    @Suppress("TooGenericExceptionCaught")
    suspend operator fun invoke(
        txId: String,
        accountUuid: AccountUuid,
        token: Long,
        isStillDisplayed: () -> Boolean,
    ): Boolean {
        val isDeleted = try {
            metadataRepository.deleteTxNote(txId, accountUuid, token)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        currentCoroutineContext().ensureActive()
        if (!isDeleted && isStillDisplayed()) showError()
        return isDeleted
    }
}
