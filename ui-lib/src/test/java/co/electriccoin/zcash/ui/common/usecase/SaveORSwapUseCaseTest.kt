package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.repository.IncomingOwner
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.FakeSwapQuote
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import io.mockk.every
import kotlinx.coroutines.flow.MutableStateFlow
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertFailsWith

class SaveORSwapUseCaseTest {
    private val quote = FakeSwapQuote(
        originAsset = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc"),
        destinationAsset = SwapAssetTestFixture.zecAsset(),
        mode = SwapMode.FLEX_INPUT,
        amountIn = BigDecimal("10000000"),
        amountInFormatted = BigDecimal("0.1"),
        amountOutFormatted = BigDecimal.ONE,
        depositAddress = "deposit",
        destinationAddress = "recipient",
        refundAddress = "refund",
    )

    private var current = true
    private val expected = SwapQuoteData.Success(quote, IncomingOwner(mockk()) { current })
    private val quotes = MutableStateFlow<SwapQuoteData?>(expected)
    private val repository = mockk<SwapRepository> { every { quote } returns quotes }
    private val metadata = mockk<MetadataRepository>()
    private val router = mockk<NavigationRouter>(relaxed = true)
    private val save = SaveORSwapUseCase(repository, metadata, router)

    @Test
    fun savesOnceBeforeFundingAndOnlyFinishesTheDisplayedQuote() = runTest {
        coEvery { metadata.trackIncoming(expected) } returns true
        save.persistBeforeFunding(expected)
        save.persistBeforeFunding(expected)
        coVerify(exactly = 1) { metadata.trackIncoming(expected) }
        verify(exactly = 0) { router.backToRoot() }
        every { repository.clearIfCurrent(expected) } returnsMany listOf(false, true)
        save(expected)
        verify(exactly = 0) { router.backToRoot() }
        save(expected)
        verify(exactly = 1) { router.backToRoot() }
    }

    @Test
    fun trackingFailureAndRevocationDuringPersistenceBlockFunding() = runTest {
        coEvery { metadata.trackIncoming(expected) } returns false
        assertFailsWith<IllegalStateException> { save.persistBeforeFunding(expected) }
        coEvery { metadata.trackIncoming(expected) } coAnswers {
            current = false
            true
        }
        assertFailsWith<IllegalStateException> { save.persistBeforeFunding(expected) }
    }

    @Test
    fun replacementDuringPersistenceBlocksFunding() = runTest {
        coEvery { metadata.trackIncoming(expected) } coAnswers {
            quotes.value = SwapQuoteData.Loading
            true
        }
        assertFailsWith<IllegalStateException> { save.persistBeforeFunding(expected) }
    }
}
