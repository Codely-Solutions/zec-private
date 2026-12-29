package co.electriccoin.zcash.ui.common.usecase

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

/**
 * [CancelSwapQuoteUseCase] tears down a pending swap quote: it clears every proposal repository and
 * the cached quote, then pops the quote screen — and must do so in that order (clear state before
 * navigating away).
 */
class CancelSwapQuoteUseCaseTest {
    private val swapRepository = mockk<SwapRepository>(relaxed = true)
    private val zashiProposalRepository = mockk<ZashiProposalRepository>(relaxed = true)
    private val keystoneProposalRepository = mockk<KeystoneProposalRepository>(relaxed = true)
    private val ledgerProposalPipeline = mockk<LedgerProposalPipeline>(relaxed = true)
    private val navigationRouter = mockk<NavigationRouter>(relaxed = true)
    private val useCase =
        CancelSwapQuoteUseCase(
            swapRepository = swapRepository,
            zashiProposalRepository = zashiProposalRepository,
            keystoneProposalRepository = keystoneProposalRepository,
            ledgerProposalPipeline = ledgerProposalPipeline,
            navigationRouter = navigationRouter
        )

    @Test
    fun expiredBackUsesTheDisplayedQuoteAndCurrentEntry() {
        val quote = SwapQuoteData.Success(mockk<SwapQuote> {
            every { mode } returns co.electriccoin.zcash.ui.common.model.SwapMode.EXACT_INPUT
            every { deadline } returns Instant.parse("2000-01-01T00:00:00Z")
        })
        val deliver = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        every { navigationRouter.custom(capture(deliver)) } returns Unit
        every { swapRepository.clearQuoteIfCurrent(quote) } returns false andThen true
        val entry = mockk<NavBackStackEntry> { every { id } returns "review" }
        var current = true
        useCase.cancelExpiredFrom("review", { current }, quote)
        val pending = deliver.captured(entry) as NavigationCommand.FromEntry

        current = false
        assertNull(pending.resolve(entry))
        verify(exactly = 0) { swapRepository.clearQuoteIfCurrent(any()) }
        current = true
        assertNull(pending.resolve(entry))
        assertEquals(NavigationCommand.Back, pending.resolve(entry))
        verify(exactly = 2) { swapRepository.clearQuoteIfCurrent(quote) }
        verify(exactly = 0) { swapRepository.clearIfCurrent(any()) }
        verify(exactly = 0) { swapRepository.clearQuote() }
    }

    @Test
    fun clearsProposalsAndQuoteThenNavigatesBack() {
        useCase()

        verify(exactly = 1) { zashiProposalRepository.clear() }
        verify(exactly = 1) { keystoneProposalRepository.clear() }
        verify(exactly = 1) { ledgerProposalPipeline.clear() }
        verify(exactly = 1) { swapRepository.clearQuote() }
        verify(exactly = 1) { navigationRouter.back() }

        // State is torn down before the screen is popped.
        verifyOrder {
            zashiProposalRepository.clear()
            keystoneProposalRepository.clear()
            ledgerProposalPipeline.clear()
            swapRepository.clearQuote()
            navigationRouter.back()
        }
    }
}
