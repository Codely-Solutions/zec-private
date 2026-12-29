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
        coEvery {
            source.markTxAsSwap(
                "deposit-address", "near", any(), any(), Zatoshi(1000), BigDecimal("0.5"),
                SwapMode.EXACT_INPUT, BigDecimal("1.23"), SwapStatus.PENDING, key, "approval",
                paymentRecipientHash("destination"), BigDecimal("1.20"),
            )
        } returns true
        val reservation = SwapFundingReservation(swapProposal(), owner, access.token(), "approval")
        assertTrue(metadata.reserveSwapFunding(reservation))
    }

    private suspend fun swapProposal(): SwapTransactionProposal {
        val walletAddress = WalletAddress.Unified.new("deposit-address")
        val quote =
            mockk<SwapQuote>(relaxed = true) {
                every { minimumAmountOut } returns BigDecimal("1.20")
                every { destinationAddress.address } returns "destination"
                every { provider } returns "near"
                every { originAsset } returns origin
                every { destinationAsset } returns this@ProcessSwapTransactionUseCaseTest.destinationAsset
                every { amountOutFormatted } returns BigDecimal("1.23")
                every { mode } returns SwapMode.EXACT_INPUT
            }
        return mockk {
            every { this@mockk.quote } returns quote
            every { destination } returns walletAddress
            every { totalFees } returns Zatoshi(1000)
            every { totalFeesUsd } returns BigDecimal("0.5")
        }
    }
}
