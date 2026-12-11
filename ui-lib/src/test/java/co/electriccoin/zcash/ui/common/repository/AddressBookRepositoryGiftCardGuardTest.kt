package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.AddressBookDataSource
import co.electriccoin.zcash.ui.common.datasource.ContactMutationExpired
import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.AddressBookKeyStorageProvider
import co.electriccoin.zcash.ui.common.provider.BlockchainProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import io.mockk.Called
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.time.Instant

/**
 * [AddressBookRepositoryImpl] is the one way into the stored address book, so it refuses a gift card link as a
 * contact's address on its own, independently of any screen or use case: nothing is written and no key is touched.
 */
class AddressBookRepositoryGiftCardGuardTest {
    private val addressBookDataSource = mockk<AddressBookDataSource>(relaxed = true)
    private val addressBookKeyStorageProvider = mockk<AddressBookKeyStorageProvider>(relaxed = true)
    private val accountDataSource =
        mockk<AccountDataSource>(relaxed = true) {
            every { zashiAccount } returns MutableStateFlow(null)
        }

    private val repository =
        AddressBookRepositoryImpl(
            addressBookDataSource = addressBookDataSource,
            addressBookKeyStorageProvider = addressBookKeyStorageProvider,
            accountDataSource = accountDataSource,
            persistableWalletProvider = mockk<PersistableWalletProvider>(relaxed = true),
            blockchainProvider = mockk<BlockchainProvider>(relaxed = true)
        )

    private val existing =
        EnhancedABContact(
            contact =
                AddressBookContact(
                    name = "Existing",
                    address = "u1existing",
                    lastUpdated = Instant.fromEpochMilliseconds(0),
                    chain = null
                ),
            blockchain = null
        )

    @Test
    fun saveContactRefusesAGiftCardLink() =
        runTest {
            GiftCardSecretFixture.all.forEach { (name, link) ->
                val exception =
                    assertFailsWith<GiftCardContactNotAllowedException>(name) {
                        repository.saveContact(name = "Card", address = link, chain = null)
                    }
                assertFalse(exception.toString().contains(link), name)
            }

            verify { addressBookDataSource wasNot Called }
            verify { addressBookKeyStorageProvider wasNot Called }
        }

    @Test
    fun updateContactRefusesAGiftCardLink() =
        runTest {
            GiftCardSecretFixture.all.forEach { (name, link) ->
                val exception =
                    assertFailsWith<GiftCardContactNotAllowedException>(name) {
                        repository.updateContact(contact = existing, name = "Card", address = link, chain = "btc")
                    }
                assertFalse(exception.toString().contains(link), name)
            }

            verify { addressBookDataSource wasNot Called }
            verify { addressBookKeyStorageProvider wasNot Called }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aDeferredAccountLookupCannotProceedWithAnExpiredContactAction() = runTest {
        val account = CompletableDeferred<ZodlAccount>()
        var permitsWrite = true
        coEvery { accountDataSource.getZashiAccount() } coAnswers { account.await() }
        val mutation = async {
            runCatching { repository.saveContact("Alias", "synthetic", null) { permitsWrite } }
        }
        runCurrent()

        permitsWrite = false
        account.complete(mockk())

        assertIs<ContactMutationExpired>(mutation.await().exceptionOrNull())
        verify { addressBookDataSource wasNot Called }
        verify { addressBookKeyStorageProvider wasNot Called }
    }
}
