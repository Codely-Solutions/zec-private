package co.electriccoin.zcash.ui.common.usecase

import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.screen.contact.ContactSaveOrigin
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.GiftCardSecretFixture
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.Runs
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Instant

/**
 * A gift card link, in any disguise of [GiftCardSecretFixture], must never be saved as a swap contact, from where it
 * would reach the swap provider. Ordinary addresses keep the uniqueness check.
 */
class ValidateSwapABContactAddressUseCaseTest {
    private val btc = SwapAssetTestFixture.blockchain("btc")
    private val zecAddress = "u1l8xunezsvhq8fgzfl7404m450nwnd76zshscn6nfys7vyz2ywyh4cc5daaq0c7q2su5lqfh23sp7fk" +
        "f3kt27ve5948mzpfdvckzaect2jtte308mkwlycj2u0eac077wu70vqcetkxf"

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

    private val synchronizer = mockk<Synchronizer>()
    private val sdk = mockk<SynchronizerProvider> {
        every { synchronizer } returns MutableStateFlow(this@ValidateSwapABContactAddressUseCaseTest.synchronizer)
        every { isCurrentSynchronizer(any()) } returns true
    }
    private val validate = ValidateSwapABContactAddressUseCase(addressBookRepository, sdk)

    @Test
    fun nativeAndExplicitZcashAreOneRecipientInBothEditors() = runTest {
        val zec = SwapAssetTestFixture.blockchain("zec")
        coEvery { synchronizer.validateAddress(zecAddress) } returns AddressType.Unified
        val native = existing.copy(
            contact = existing.contact.copy(address = zecAddress, chain = null), blockchain = null
        )
        val explicit = native.copy(contact = native.contact.copy(chain = "ZEC"), blockchain = zec)
        val direct = ValidateZashiABContactAddressUseCase(addressBookRepository, sdk)
        every { addressBookRepository.contacts } returns MutableStateFlow(listOf(native))
        assertEquals(ContactAddressValidationResult.NotUnique, validate(zecAddress, zec))
        every { addressBookRepository.contacts } returns MutableStateFlow(listOf(explicit))
        assertEquals(ContactAddressValidationResult.NotUnique, direct(zecAddress))
        every { addressBookRepository.contacts } returns MutableStateFlow(listOf(explicit, native))
        assertEquals(ContactAddressValidationResult.Valid, direct(zecAddress, native))
        assertEquals(ContactAddressValidationResult.Valid, validate(zecAddress, zec, explicit))
    }

    @Test
    fun alternateSpellingsOfWitnessAndCashAddressesAreAlreadyInTheBook() = runTest {
        val witness = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"
        val cash = "qpm2qsznhks23z7629mms6s4cwef74vcwvy22gdx6a"
        val bch = SwapAssetTestFixture.blockchain("bch")
        val first = existing.copy(contact = existing.contact.copy(address = witness))
        val second = existing.copy(contact = existing.contact.copy(address = cash, chain = "bch"), blockchain = bch)
        every { addressBookRepository.contacts } returns MutableStateFlow(listOf(first, second))
        assertEquals(ContactAddressValidationResult.NotUnique, validate(witness.uppercase(), btc))
        assertEquals(ContactAddressValidationResult.NotUnique, validate("bitcoincash:$cash", bch))
        assertEquals(ContactAddressValidationResult.Valid, validate(cash.uppercase(), bch, exclude = second))
    }

    @Test
    fun evmCaseDoesNotCreateAnotherRecipientOnTheSameNetwork() = runTest {
        val eth = SwapAssetTestFixture.blockchain("eth")
        val address = "0x" + "a".repeat(40)
        val saved = existing.copy(contact = existing.contact.copy(address = address, chain = "ETH"), blockchain = eth)
        every { addressBookRepository.contacts } returns MutableStateFlow(listOf(saved))
        val upper = "0x" + "A".repeat(40)
        assertEquals(ContactAddressValidationResult.NotUnique, validate(upper, eth))
        assertEquals(ContactAddressValidationResult.Valid, validate(upper, SwapAssetTestFixture.blockchain("base")))
        assertEquals(ContactAddressValidationResult.Valid, validate(upper, eth, exclude = saved))
    }

    @Test
    fun ethereumLinkCannotBecomeASuiOrNearContactEvenWhenSaveBeatsValidation() = runTest {
        val navigation = mockk<NavigationRouter>()
        val save = SaveABContactUseCase(addressBookRepository, navigation, sdk)
        val update = UpdateABContactUseCase(addressBookRepository, navigation, sdk)
        val uri = "ethereum:0x" + "1".repeat(40)
        for (network in listOf("sui", "near")) {
            val chain = SwapAssetTestFixture.blockchain(network)
            assertEquals(ContactAddressValidationResult.Invalid, validate(uri, chain))
            assertEquals(ABContactSaveResult.InvalidAddress, save("New", uri, network))
            assertEquals(ABContactSaveResult.InvalidAddress, update(existing, "Change", uri, network))
        }
        coVerify(exactly = 0) { addressBookRepository.saveContact(any(), any(), any(), any()) }
        coVerify(exactly = 0) { addressBookRepository.updateContact(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { navigation.back() }
    }

    @Test
    fun equivalentSuiAddressIsAlreadyInTheBook() = runTest {
        val sui = SwapAssetTestFixture.blockchain("sui")
        val legacy = existing.copy(contact = existing.contact.copy(address = "0x1", chain = "SUI"), blockchain = sui)
        val full = "0x${"1".padStart(64, '0')}"
        val duplicate = legacy.copy(contact = legacy.contact.copy(address = full, name = "Another entry"))
        every { addressBookRepository.contacts } returns MutableStateFlow(listOf(legacy, duplicate))
        assertEquals(ContactAddressValidationResult.NotUnique, validate(full, sui))
        assertEquals(ContactAddressValidationResult.Valid, validate(full, sui, exclude = legacy))
    }

    @Test
    fun addressRejectedByTheWalletCannotBeAnExplicitZecContact() = runTest {
        val zec = SwapAssetTestFixture.blockchain("zec")
        val address = zecAddress
        coEvery { synchronizer.validateAddress(address) } returns AddressType.Invalid("fixture")
        val navigation = mockk<NavigationRouter>()
        val save = SaveABContactUseCase(addressBookRepository, navigation, sdk)
        val update = UpdateABContactUseCase(addressBookRepository, navigation, sdk)

        assertEquals(ContactAddressValidationResult.Invalid, validate(address, zec))
        assertEquals(ABContactSaveResult.InvalidAddress, save("New", address, "ZEC"))
        assertEquals(ABContactSaveResult.InvalidAddress, update(existing, "Updated", address, "zec"))
        assertEquals(ABContactSaveResult.InvalidAddress, save("New", address, null))
        assertEquals(ABContactSaveResult.InvalidAddress, update(existing, "Updated", address, null))
        coVerify(exactly = 5) { synchronizer.validateAddress(address) }
        coVerify(exactly = 0) { addressBookRepository.saveContact(any(), any(), any(), any()) }
        coVerify(exactly = 0) { addressBookRepository.updateContact(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { navigation.back() }

        every { sdk.synchronizer } returns MutableStateFlow(null)
        assertEquals(ABContactSaveResult.StorageFailure, save("New", address, "zec"))
        assertEquals(ABContactSaveResult.StorageFailure, update(existing, "Updated", address, "zec"))
        coVerify(exactly = 0) { addressBookRepository.saveContact(any(), any(), any(), any()) }
        coVerify(exactly = 0) { addressBookRepository.updateContact(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { navigation.back() }
    }

    @Test
    fun aPrefilledZecAddressIsRecheckedWhenTheWalletBecomesReady() = runTest {
        val zec = SwapAssetTestFixture.blockchain("zec")
        val engines = MutableStateFlow<Synchronizer?>(null)
        every { sdk.synchronizer } returns engines
        coEvery { synchronizer.validateAddress(zecAddress) } returns AddressType.Unified
        val results = Channel<ContactAddressValidationResult?>(Channel.UNLIMITED)
        backgroundScope.launch {
            validate.observe(MutableStateFlow(zecAddress), MutableStateFlow(zec)).collect { results.send(it) }
        }

        assertEquals(ContactAddressValidationResult.Unavailable, results.receive())
        engines.value = synchronizer
        assertEquals(ContactAddressValidationResult.Valid, results.receive())
        engines.value = null
        assertEquals(ContactAddressValidationResult.Unavailable, results.receive())
    }

    @Test
    fun leavingDuringZecValidationDoesNotWriteOrCloseAnotherScreen() = runTest {
        val entered = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        coEvery { synchronizer.validateAddress(zecAddress) } coAnswers {
            entered.complete(Unit)
            proceed.await()
            AddressType.Unified
        }
        val navigation = mockk<NavigationRouter>()
        val save = SaveABContactUseCase(addressBookRepository, navigation, sdk)
        var current = true
        val origin = ContactSaveOrigin("edit") { current }
        val saving = async { save("New", zecAddress, "ZEC", origin) }
        entered.await()
        current = false
        proceed.complete(Unit)

        assertEquals(ABContactSaveResult.ActionEnded, saving.await())
        coVerify(exactly = 0) { addressBookRepository.saveContact(any(), any(), any(), any()) }
        verify(exactly = 0) { navigation.back() }
        verify(exactly = 0) { navigation.custom(any()) }
    }

    @Test
    fun contactSaveClosesOnlyItsOwnVisitThroughGuardedBack() = runTest {
        val pending = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        val navigation = mockk<NavigationRouter> { every { custom(capture(pending)) } just Runs }
        coEvery { synchronizer.validateAddress(zecAddress) } returns AddressType.Unified
        coEvery { addressBookRepository.saveContact("New", zecAddress, "ZEC", any()) } returns Unit
        val save = SaveABContactUseCase(addressBookRepository, navigation, sdk)
        var current = true
        val origin = ContactSaveOrigin("edit") { current }
        val entry = mockk<NavBackStackEntry> { every { id } returns "edit" }
        assertEquals(ABContactSaveResult.Saved, save("New", zecAddress, "ZEC", origin))
        val action = assertIs<NavigationCommand.FromEntry>(pending.captured.invoke(entry))
        assertEquals(NavigationCommand.Back, action.resolve(entry))
        current = false
        assertNull(action.resolve(entry))
        verify(exactly = 0) { navigation.back() }
        coVerify(exactly = 1) { addressBookRepository.saveContact("New", zecAddress, "ZEC", any()) }
    }

    @Test
    fun giftCardLinkIsRejected() =
        runTest {
            GiftCardSecretFixture.all.forEach { (name, link) ->
                assertEquals(ContactAddressValidationResult.GiftCardLink, validate(link, btc), name)
                assertEquals(ContactAddressValidationResult.GiftCardLink, validate(link, null), name)
            }
            verify(exactly = 0) { addressBookRepository.contacts }
        }

    @Test
    fun ordinaryAddressesKeepTheUniquenessCheck() =
        runTest {
            assertEquals(ContactAddressValidationResult.Valid, validate("1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa", btc))
            assertEquals(ContactAddressValidationResult.NotUnique, validate(existing.address, btc))
            assertEquals(ContactAddressValidationResult.Valid, validate(existing.address, btc, exclude = existing))
        }

    @Test
    fun invalidAddressAndMissingNetworkAreRejectedBeforeContactLookup() = runTest {
        assertEquals(ContactAddressValidationResult.Invalid, validate("bc1qinvalid", btc))
        assertEquals(ContactAddressValidationResult.Invalid, validate(existing.address, null))
        assertEquals(
            ContactAddressValidationResult.Invalid,
            validate("ethereum:0x1111111111111111111111111111111111111111@1", btc)
        )
        verify(exactly = 0) { addressBookRepository.contacts }
    }

    @Test
    fun paymentUriUsesParsedAddressForDuplicateCheck() = runTest {
        assertEquals(ContactAddressValidationResult.NotUnique, validate("bitcoin:${existing.address}", btc))
    }

    @Test
    fun amountBearingPaymentUriIsRejectedBeforeContactLookup() = runTest {
        assertEquals(
            ContactAddressValidationResult.Invalid,
            validate("bitcoin:${existing.address}?amount=1", btc)
        )
        verify(exactly = 0) { addressBookRepository.contacts }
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
