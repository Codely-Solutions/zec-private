package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.fixture.AccountFixture
import cash.z.ecc.android.sdk.model.PersistableWallet
import cash.z.ecc.android.sdk.model.ZcashNetwork
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.LightWalletEndpointProvider
import co.electriccoin.zcash.ui.common.provider.MigrationGateBypassStorageProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class RetiredMigrationEndpointTest {
    @Test
    fun workerAndForegroundRequireWalletAndTransportAdmissionBeforeOpeningTheRecordedAccount() = runTest {
        val context = mockk<Context>()
        val retired = LightWalletEndpoint("eu2.zec.stardust.rest", 443, true)
        val fallback = LightWalletEndpoint("zec.rocks", 443, true)
        val candidate = mockk<PersistableWallet> {
            every { network } returns ZcashNetwork.Mainnet
            every { endpoint } returns retired
        }
        var admitted = false
        val wallet = mockk<PersistableWalletProvider> {
            coEvery { getPersistableWallet() } returns candidate
            coEvery { getPersistableWallet(requireSdkAdmission = true) } answers { candidate.takeIf { admitted } }
        }
        val id = AccountFixture.new(accountUuid = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff"))
        val selected = mockk<WalletAccount> { every { sdkAccount } returns id }
        val accounts = mockk<AccountDataSource> { every { allAccounts } returns MutableStateFlow(listOf(selected)) }
        val gate = mockk<MigrationGateBypassStorageProvider> { coEvery { isEnabled() } returns false }
        val endpoints = mockk<LightWalletEndpointProvider> {
            every { getDecommissionedHosts() } returns setOf(retired.host)
            every { getDefaultEndpoint() } returns fallback
        }
        val tor = mockk<IsTorEnabledStorageProvider> {
            coEvery { get() } throws IllegalStateException("Wallet transport is temporarily unavailable")
        }
        val resolver = GetOrchardMigrationSdkUseCase(context, wallet, mockk(), accounts, gate, endpoints, tor)
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        mockkObject(OrchardMigrationSdk.Companion)
        try {
            coEvery { OrchardMigrationSdk.new(context, ZcashNetwork.Mainnet, fallback, id.accountUuid) } returns sdk

            val owner = id.accountUuid.toStorageKeyId()
            assertEquals(MigrationSdkLookup.NotReady, resolver.lookup(owner))
            assertNull(resolver.fromHydratedAccounts(owner))
            coVerify(exactly = 0) { OrchardMigrationSdk.new(any(), any(), any(), any()) }

            admitted = true
            assertEquals(MigrationSdkLookup.NotReady, resolver.lookup(owner))
            assertFailsWith<IllegalStateException> { resolver.fromHydratedAccounts(owner) }
            coVerify(exactly = 0) { OrchardMigrationSdk.new(any(), any(), any(), any()) }

            coEvery { tor.get() } returns true
            assertEquals(MigrationSdkLookup.Ready(sdk), resolver.lookup(owner))
            coVerify(exactly = 1) { OrchardMigrationSdk.new(context, ZcashNetwork.Mainnet, fallback, id.accountUuid) }
        } finally {
            unmockkObject(OrchardMigrationSdk.Companion)
        }
    }
}
