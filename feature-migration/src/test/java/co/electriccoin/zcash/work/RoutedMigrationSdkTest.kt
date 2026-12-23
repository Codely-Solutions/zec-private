package co.electriccoin.zcash.work

import cash.z.ecc.android.sdk.NetworkPrivacyOptions
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.usecase.RoutedMigrationSdk
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFailsWith

class RoutedMigrationSdkTest {
    @Test
    fun changedRouteAfterQuietGapStopsBeforeSdkSubmission() = runTest {
        val delegate = mockk<OrchardMigrationSdk>()
        val wallet = mockk<PersistableWalletProvider>()
        val endpoint = LightWalletEndpoint("previous.invalid", 443, true)
        val sdk = RoutedMigrationSdk(delegate, wallet, endpoint, 42L)
        coEvery { wallet.onMigrationRoute<Any>(endpoint, 42L, any()) } throws IllegalStateException()
        assertFailsWith<IllegalStateException> {
            sdk.executeNextPendingTransfer(NetworkPrivacyOptions(useTor = true), useEstimatedTip = true)
        }
        coVerify(exactly = 0) { delegate.executeNextPendingTransfer(any(), any()) }
    }
}
