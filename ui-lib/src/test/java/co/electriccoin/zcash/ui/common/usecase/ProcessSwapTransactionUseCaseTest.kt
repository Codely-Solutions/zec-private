package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.MetadataDataSource
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.MetadataRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.SwapFundingReservation
import co.electriccoin.zcash.ui.common.repository.paymentRecipientHash
import co.electriccoin.zcash.ui.common.serialization.metadata.MetadataKey
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class ProcessSwapTransactionUseCaseTest {
    private val origin = SwapAssetTestFixture.zecAsset()
    private val destinationAsset = SwapAssetTestFixture.asset()

    @Test
    fun reservationStoresTheReviewedMinimumAndRecipientBeforeSending() = runTest {
        val owner = EditAccountFixtures.zodl()
        val key = mockk<MetadataKey>()
        val access = WalletWriteAccess()
        val source = mockk<MetadataDataSource>()
        val metadata = MetadataRepositoryImpl(
            accountDataSource = mockk(relaxed = true),
            metadataDataSource = source,
            metadataKeyStorageProvider = mockk { coEvery { get(owner.sdkAccount.accountUuid) } returns key },
            persistableWalletProvider = mockk(),
            simpleSwapAssetProvider = mockk(relaxed = true),
            walletWriteAccess = access,
        )
        val slot = io.mockk.slot<co.electriccoin.zcash.ui.common.model.metadata.SwapMetadataV3>()
        coEvery { source.reserveSwap(capture(slot), key) } returns true
        for (mode in listOf(SwapMode.EXACT_INPUT, SwapMode.EXACT_OUTPUT)) {
            val reservation = SwapFundingReservation(swapProposal(mode), owner, access.token(), "approval")
            assertTrue(metadata.reserveSwapFunding(reservation))
            val record = slot.captured
            assertEquals("deposit-address", record.depositAddress)
            assertEquals("near", record.provider)
            assertEquals("approval", record.fundingReservation)
            assertEquals(Zatoshi(1000), record.totalFees)
            assertEquals(BigDecimal("0.5"), record.totalFeesUsd)
            assertEquals(BigDecimal("1.23"), record.amountOutFormatted)
            assertEquals(SwapStatus.PENDING, record.status)
            assertEquals(mode == SwapMode.EXACT_INPUT, record.exactInput)
            assertEquals(paymentRecipientHash("destination"), record.approvedRecipientHash)
            assertEquals(BigDecimal(if (mode == SwapMode.EXACT_INPUT) "1.20" else "1.23"), record.approvedOutput)
            assertEquals(null, record.originalDepositDeadlineMillis)
            assertEquals(paymentRecipientHash("fresh"), record.approvedRefundHash)
        }
    }

    private suspend fun swapProposal(selectedMode: SwapMode): SwapTransactionProposal {
        val walletAddress = WalletAddress.Unified.new("deposit-address")
        val quote =
            mockk<SwapQuote>(relaxed = true) {
                every { minimumAmountOut } returns BigDecimal("1.20")
                every { destinationAddress.address } returns "destination"
                every { refundAddress.address } returns "fresh"
                every { provider } returns "near"
                every { originAsset } returns origin
                every { destinationAsset } returns this@ProcessSwapTransactionUseCaseTest.destinationAsset
                every { amountOutFormatted } returns BigDecimal("1.23")
                every { mode } returns selectedMode
            }
        return mockk {
            every { this@mockk.quote } returns quote
            every { destination } returns walletAddress
            every { totalFees } returns Zatoshi(1000)
            every { totalFeesUsd } returns BigDecimal("0.5")
        }
    }
}
