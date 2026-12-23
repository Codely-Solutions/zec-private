package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.TransactionNoteOwner
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TransactionMetadataEditUseCaseTest {
    private val metadataRepository = mockk<MetadataRepository>()
    private val owner = AccountUuid.new(ByteArray(16) { 1 })
    private val showError = mockk<ShowErrorUseCase>(relaxed = true)

    @Test
    fun savingANoteReturnsTheResultAndReportsOnlyToItsVisit() =
        runTest {
            val useCase = CreateOrUpdateTransactionNoteUseCase(metadataRepository, showError)
            coEvery { metadataRepository.createOrUpdateTxNote("tx1", "note", owner, 7L) } returns false

            assertFalse(useCase("tx1", "  note  ", owner, 7L) { false })
            verify(exactly = 0) { showError(any()) }
            assertFalse(useCase("tx1", "  note  ", owner, 7L) { true })

            verify(exactly = 1) { showError(any()) }

            coEvery { metadataRepository.createOrUpdateTxNote("tx1", "note", owner, 7L) } returns true
            assertTrue(useCase("tx1", "note", owner, 7L) { true })

            verify(exactly = 1) { showError(any()) }
        }

    @Test
    fun deletingANoteReturnsTheRepositoryResult() =
        runTest {
            val useCase = DeleteTransactionNoteUseCase(metadataRepository, showError)
            coEvery { metadataRepository.deleteTxNote("tx1", owner, 7L) } returns false

            assertFalse(useCase("tx1", owner, 7L) { true })

            verify(exactly = 1) { showError(any()) }

            coEvery { metadataRepository.deleteTxNote("tx1", owner, 7L) } returns true
            assertTrue(useCase("tx1", owner, 7L) { true })

            verify(exactly = 1) { showError(any()) }
        }

    @Test
    fun flippingABookmarkReturnsTheRepositoryResult() =
        runTest {
            val useCase = FlipTransactionBookmarkUseCase(metadataRepository, showError)
            coEvery { metadataRepository.flipTxBookmark("tx1", TransactionNoteOwner(owner, 7L)) } returns false

            assertFalse(useCase("tx1", TransactionNoteOwner(owner, 7L)))
            verify(exactly = 1) { showError(any()) }

            coEvery { metadataRepository.flipTxBookmark("tx1", TransactionNoteOwner(owner, 7L)) } returns true
            assertTrue(useCase("tx1", TransactionNoteOwner(owner, 7L)))
            verify(exactly = 1) { showError(any()) }
        }
}
