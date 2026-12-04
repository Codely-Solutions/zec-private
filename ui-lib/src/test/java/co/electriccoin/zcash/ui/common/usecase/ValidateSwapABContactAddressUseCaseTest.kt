package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.GiftCardSecretFixture
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * A gift card link, in any disguise of [GiftCardSecretFixture], must never be saved as a swap contact, from where it
 * would reach the swap provider. Ordinary addresses keep the uniqueness check.
 */
class ValidateSwapABContactAddressUseCaseTest {
    private val btc = SwapAssetTestFixture.blockchain("btc")

    private val existing =
        EnhancedABContact(
            contact =
                AddressBookContact(
                    name = "Existing",
                    address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
                    lastUpdated = Instant.fromEpochMilliseconds(0),
                    chain = "btc"
                ),
            blockchain = btc
        )

    private val addressBookRepository =
        mockk<AddressBookRepository> {
            every { contacts } returns MutableStateFlow(listOf(existing))
        }

    private val validate = ValidateSwapABContactAddressUseCase(addressBookRepository, mockk<SynchronizerProvider>())

    @Test
    fun giftCardLinkIsRejected() =
        runTest {
            GiftCardSecretFixture.all.forEach { (name, link) ->
                assertEquals(ContactAddressValidationResult.GiftCardLink, validate(link, btc), name)
                assertEquals(ContactAddressValidationResult.GiftCardLink, validate(link, null), name)
            }
            coVerify(exactly = 0) { addressBookRepository.contacts }
        }

    @Test
    fun ordinaryAddressesKeepTheUniquenessCheck() =
        runTest {
            assertEquals(ContactAddressValidationResult.Valid, validate("1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa", btc))
            assertEquals(ContactAddressValidationResult.NotUnique, validate(existing.address, btc))
            assertEquals(ContactAddressValidationResult.Valid, validate(existing.address, btc, exclude = existing))
        }

    @Test
    fun keepingTheOriginalRecipientPermitsRenamingALegacyDuplicate() = runTest {
        val duplicate = existing.copy(contact = existing.contact.copy(name = "Another contact"), blockchain = null)
        every { addressBookRepository.contacts } returns MutableStateFlow(listOf(existing, duplicate))

        assertEquals(ContactAddressValidationResult.NotUnique, validate(existing.address, btc))
        assertEquals(ContactAddressValidationResult.Valid, validate(existing.address, btc, exclude = duplicate))
    }

    @Test
    fun aLegacyShortRecipientCanKeepItsStoredSpellingDuringRename() = runTest {
        val sui = SwapAssetTestFixture.blockchain("sui")
        val legacy = existing.copy(contact = existing.contact.copy(address = "0x1", chain = "sui"), blockchain = sui)
        val canonical = legacy.copy(contact = legacy.contact.copy(address = "0x${"1".padStart(64, '0')}"))
        every { addressBookRepository.contacts } returns MutableStateFlow(listOf(legacy, canonical))

        assertEquals(ContactAddressValidationResult.NotUnique, validate(legacy.address, sui))
        assertEquals(ContactAddressValidationResult.Valid, validate(legacy.address, sui, exclude = legacy))
    }

    @Test
    fun aStoredShortRecipientBlocksItsCanonicalDuplicate() = runTest {
        val sui = SwapAssetTestFixture.blockchain("sui")
        val legacy = existing.copy(contact = existing.contact.copy(address = "0x1", chain = "SUI"), blockchain = sui)
        every { addressBookRepository.contacts } returns MutableStateFlow(listOf(legacy))

        assertEquals(ContactAddressValidationResult.NotUnique, validate("0x${"1".padStart(64, '0')}", sui))
    }

    @Test
    fun invalidAddressAndMissingNetworkAreRejectedBeforeContactLookup() = runTest {
        assertEquals(ContactAddressValidationResult.Invalid, validate("bc1qinvalid", btc))
        assertEquals(ContactAddressValidationResult.Invalid, validate(existing.address, null))
        assertEquals(
            ContactAddressValidationResult.Invalid,
            validate("ethereum:0x1111111111111111111111111111111111111111@1", btc)
        )
        coVerify(exactly = 0) { addressBookRepository.contacts }
    }

    @Test
    fun paymentUriUsesParsedAddressForDuplicateCheck() = runTest {
        assertEquals(ContactAddressValidationResult.NotUnique, validate("bitcoin:${existing.address}", btc))
    }

    @Test
    fun aLegacyPaymentUriCanKeepItsStoredSpellingDuringRename() = runTest {
        val uri = "bitcoin:${existing.address}"
        val legacy = existing.copy(contact = existing.contact.copy(name = "Legacy", address = uri))
        every { addressBookRepository.contacts } returns MutableStateFlow(listOf(existing, legacy))

        assertEquals(ContactAddressValidationResult.NotUnique, validate(uri, btc))
        assertEquals(ContactAddressValidationResult.Valid, validate(uri, btc, exclude = legacy))
    }

    @Test
    fun amountBearingPaymentUriIsRejectedBeforeContactLookup() = runTest {
        assertEquals(
            ContactAddressValidationResult.Invalid,
            validate("bitcoin:${existing.address}?amount=1", btc)
        )
        coVerify(exactly = 0) { addressBookRepository.contacts }
    }

    @Test
    fun invalidLegacyContactsRemainUnchangedDuringValidation() = runTest {
        val legacy = existing.copy(contact = existing.contact.copy(address = "legacy-invalid-address"))
        val contacts = MutableStateFlow(listOf(legacy))
        every { addressBookRepository.contacts } returns contacts
        assertEquals(ContactAddressValidationResult.Invalid, validate(legacy.address, btc))
        assertEquals(listOf(legacy), contacts.value)
        coVerify(exactly = 0) { addressBookRepository.saveContact(any(), any(), any(), any()) }
        coVerify(exactly = 0) { addressBookRepository.updateContact(any(), any(), any(), any(), any()) }
    }
}
