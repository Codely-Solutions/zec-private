package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.UnifiedAddressRequest
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import co.electriccoin.zcash.di.useCaseModule
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * [GetGiftCardDestinationAddressUseCase] sweeps a gift card to the selected account's Orchard-only address, never to
 * a transparent or Sapling receiver.
 */
class GetGiftCardDestinationAddressUseCaseTest {
    private val account = mockk<Account>(relaxed = true)
    private val walletAccount = mockk<WalletAccount> {
        every { name } returns co.electriccoin.zcash.ui.design.util.stringRes("Savings")
        every { isSpendable } returns false
        every { sdkAccount } returns account
        every { isSelected } returns true
    }
    private val access = AppAccessSession().apply { unlock() }
    private var revision = 0L
    private var sameEngine = true
    private val accounts = MutableStateFlow<List<WalletAccount>?>(listOf(walletAccount))
    private val accountDataSource = mockk<AccountDataSource> {
        every { allAccounts } returns accounts
        every { selectionRevision } answers { revision }
        coEvery { confirmSelection(walletAccount) } answers { ConfirmedAccountSelection { sameEngine } }
    }
    private val engine = mockk<Synchronizer>()
    private val provider = mockk<SynchronizerProvider> {
        coEvery { getSynchronizer() } returns engine
        every { isCurrentSynchronizer(engine) } answers { sameEngine }
    }
    private val destination = GetGiftCardDestinationAddressUseCase(accountDataSource, provider, access)

    @Test
    fun staleAccountOrMissingSelectionCannotStartRedemption() {
        accounts.value = null
        assertNull(destination.prepare(walletAccount))
        accounts.value = listOf(mockk<WalletAccount>(relaxed = true) { every { isSelected } returns true })
        assertNull(destination.prepare(walletAccount))
    }

    @Test
    fun selectionChangeBeforeLookupRejectsEvenIfOriginalRowReturns() = runTest {
        val resolve = checkNotNull(destination.prepare(walletAccount))
        revision += 2
        assertFailsWith<IllegalStateException> { resolve() }
        coVerify(exactly = 0) { provider.getSynchronizer() }
    }

    @Test
    fun relockDuringLookupRejectsEvenAfterUnlock() = runTest {
        coEvery { engine.getCustomUnifiedAddress(account, UnifiedAddressRequest.Orchard) } answers {
            access.lock()
            access.unlock()
            ORCHARD_ADDRESS
        }
        val resolve = checkNotNull(destination.prepare(walletAccount))
        assertFailsWith<IllegalStateException> { resolve() }
    }

    @Test
    fun orchardDestinationExpiresWithItsEngine() = runTest {
        coEvery { engine.getCustomUnifiedAddress(account, UnifiedAddressRequest.Orchard) } returns ORCHARD_ADDRESS
        val resolve = checkNotNull(destination.prepare(walletAccount))
        val bound = resolve()
        assertEquals(ORCHARD_ADDRESS, bound.address)
        assertEquals(walletAccount.name, bound.account.name)
        assertEquals(true, bound.account.viewOnly)
        assertEquals(true, bound.permits())
        sameEngine = false
        assertFalse(bound.permits())
    }

    @Test
    fun applicationFactoryUsesTheSharedGrantAndConfirmedSelection() = runTest {
        val dependencies = module {
            single { access }
            single { accountDataSource }
            single { provider }
        }
        val graph = koinApplication { modules(useCaseModule, dependencies) }
        try {
            val bound = graph.koin.get<GetGiftCardDestinationAddressUseCase>()
            coEvery { accountDataSource.confirmSelection(walletAccount) } returns null
            val resolve = checkNotNull(bound.prepare(walletAccount))
            assertFailsWith<IllegalStateException> { resolve() }
            coVerify(exactly = 0) { provider.getSynchronizer() }
            access.lock()
            assertNull(bound.prepare(walletAccount))
        } finally {
            graph.close()
        }
    }

    private companion object {
        const val ORCHARD_ADDRESS = "u1orchardonly"
    }
}
