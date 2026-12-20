package co.electriccoin.zcash.ui.common.usecase

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.common.repository.SwapRepository

class SaveORSwapUseCase(
    private val swapRepository: SwapRepository,
    private val metadataRepository: MetadataRepository,
    private val navigationRouter: NavigationRouter,
    // private val ephemeralAddressRepository: EphemeralAddressRepository,
) {
    // The confirmation screen only offers this action after tracking was saved.
    internal operator fun invoke(expected: SwapQuoteData.Success) {
        if (swapRepository.clearIfCurrent(expected)) navigationRouter.backToRoot()
    }

    private val tracking = Mutex()
    private var savedId: String? = null

    suspend fun persistBeforeFunding(expected: SwapQuoteData.Success) = tracking.withLock {
        val owner = checkNotNull(expected.incoming)
        check(owner.permits() && swapRepository.quote.value === expected)
        if (savedId != expected.publicationId) {
            check(metadataRepository.trackIncoming(expected)) { "Unable to save swap tracking before funding" }
            savedId = expected.publicationId
        }
        check(owner.permits() && swapRepository.quote.value === expected)
    }
}
