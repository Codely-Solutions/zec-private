package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FixEphemeralAddressUseCaseTest {
    private val engine = mockk<Synchronizer>()
    private val sdk = Account.new(AccountUuid.new(ByteArray(16)))
    private val account = mockk<WalletAccount> {
        every { isSelected } returns true
        every { sdkAccount } returns sdk
    }
    private var selected = true
    private var enabled = true
    private var visible = true
    private val access = AppAccessSession().apply { unlock() }
    private val status = mockk<GetSwapStatusUseCase>()
    private val useCase = FixEphemeralAddressUseCase(
        mockk<SynchronizerProvider> {
            every { synchronizer } returns MutableStateFlow(engine)
            every { isCurrentSynchronizer(engine) } returns true
        },
        mockk<AccountDataSource> {
            every { allAccounts } returns MutableStateFlow(listOf(account))
            every { selectionRevision } returns 1L
            coEvery { confirmSelection(account) } returns ConfirmedAccountSelection { selected }
        },
        status,
        mockk<IsTorEnabledStorageProvider> { coEvery { get() } answers { enabled } },
        access,
        WalletWriteAccess(),
        WalletTransportAccess(),
    )

    @Test
    fun lateDestinationCannotCrossScreenAccountLockOrTorBoundary() = runTest {
        coEvery { engine.validateAddress("deposit") } returns AddressType.Invalid("fixture")
        coEvery { engine.validateAddress("destination") } returns AddressType.Transparent
        for (invalidate in listOf({ visible = false }, { selected = false }, { enabled = false }, { access.lock() })) {
            visible = true
            selected = true
            enabled = true
            coEvery { status("deposit") } coAnswers {
                delay(1)
                invalidate()
                mockk<SwapQuoteStatusData> { every { recipientAddress } returns "destination" }
            }
            assertFailsWith<IllegalStateException> { useCase("deposit") { visible } }
        }
        coVerify(exactly = 0) { engine.fetchUtxosByAddress(any(), any()) }
    }

    @Test
    fun checksOnlyTransparentAddressesForCapturedAccount() = runTest {
        coEvery { engine.validateAddress("unified") } returns AddressType.Unified
        coEvery { engine.validateAddress("transparent") } returns AddressType.Transparent
        coEvery { engine.fetchUtxosByAddress(sdk.accountUuid, "transparent") } returns true
        assertFailsWith<IllegalStateException> { useCase("unified") { true } }
        assertTrue(useCase("transparent") { true })
        coVerify(exactly = 1) { engine.fetchUtxosByAddress(any(), any()) }
    }
}
