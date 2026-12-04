package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.model.SwapBlockchain
import co.electriccoin.zcash.ui.common.model.navigationIdentity
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Editing an existing contact whose chain is no longer curated must still resolve the original record.
 */
class GetABContactByIdUseCaseTest {
    private val doge = contact(name = "Doge", address = "doge-address", chain = "doge")

    private val addressBookRepository =
        mockk<AddressBookRepository> {
            every { contacts } returns flowOf(listOf(doge))
        }

    private val useCase = GetABContactByIdUseCase(addressBookRepository)

    @Test
    fun resolvesNonCuratedContactByItsIdentity() =
        runTest {
            assertEquals(doge, useCase(doge.contact.navigationIdentity))
        }

    @Test
    fun returnsNullWhenAddressDoesNotMatch() =
        runTest {
            val other = contact(name = doge.name, address = "other-address", chain = "doge")
            assertNull(useCase(other.contact.navigationIdentity))
        }

    @Test
    fun duplicateLegacyRecipientsRequireTheIdentityOfTheTappedRecord() = runTest {
        val second = contact(name = "Other Doge", address = doge.address, chain = "doge")
        every { addressBookRepository.contacts } returns flowOf(listOf(doge, second))

        assertEquals(second, useCase(second.contact.navigationIdentity))
    }

    @Test
    fun aRestoredTargetDoesNotOpenAnotherRecordAfterTheOriginalChanges() = runTest {
        val second = contact(name = "Other Doge", address = doge.address, chain = "doge")
        val changed = second.copy(contact = second.contact.copy(name = "Updated Doge"))
        every { addressBookRepository.contacts } returns flowOf(listOf(doge, changed))

        assertNull(useCase(second.contact.navigationIdentity))
    }

    @Test
    fun aLegacyContactUsesItsStoredChainWhenProviderDisplayMetadataIsMissing() = runTest {
        val hiddenChain = doge.copy(blockchain = null)
        every { addressBookRepository.contacts } returns flowOf(listOf(hiddenChain))

        assertEquals(hiddenChain, useCase(doge.contact.navigationIdentity))
    }

    @Test
    fun duplicatedIdenticalRecordsAreUnavailable() = runTest {
        every { addressBookRepository.contacts } returns flowOf(listOf(doge, doge.copy()))

        assertNull(useCase(doge.contact.navigationIdentity))
    }

    private fun contact(name: String, address: String, chain: String?): EnhancedABContact =
        EnhancedABContact(
            contact =
                AddressBookContact(
                    name = name,
                    address = address,
                    lastUpdated = kotlin.time.Instant.fromEpochSeconds(0),
                    chain = chain,
                ),
            blockchain =
                chain?.let {
                    SwapBlockchain(chainTicker = it, chainName = stringRes(it), chainIcon = imageRes(it))
                }
        )
}
