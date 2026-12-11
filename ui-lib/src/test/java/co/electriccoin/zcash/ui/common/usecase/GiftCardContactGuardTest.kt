package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.GiftCardSecretFixture
import io.mockk.Called
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * A gift card link carries the card's spending key, so it is never saved as a contact: the Zashi contact validation
 * reports it, and the save and update use cases refuse it on their own, whatever the screen validated, before anything
 * is saved or any navigation happens. Ordinary addresses are saved as before.
 */
class GiftCardContactGuardTest {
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

    private val addressBookRepository =
        mockk<AddressBookRepository>(relaxed = true) {
            every { contacts } returns MutableStateFlow(listOf(existing))
        }

    private val navigationRouter = mockk<NavigationRouter>(relaxed = true)
    private val contactAccess = ContactMutationAccess(
        navigationRouter, AppAccessSession().apply { unlock() }, WalletWriteAccess()
    )

    private val sdkSynchronizer = mockk<Synchronizer>()

    private val synchronizerProvider =
        mockk<SynchronizerProvider> {
            coEvery { getSynchronizer() } returns sdkSynchronizer
            every { synchronizer } returns MutableStateFlow(sdkSynchronizer)
            every { isCurrentEngine(sdkSynchronizer) } returns true
        }

    @Test
    fun zashiContactValidationReportsAGiftCardLinkWithoutAskingTheSdk() =
        runTest {
            val validate = ValidateZashiABContactAddressUseCase(addressBookRepository, synchronizerProvider)

            GiftCardSecretFixture.all.forEach { (name, link) ->
                assertEquals(ContactAddressValidationResult.GiftCardLink, validate(link), name)
            }
            coVerify { synchronizerProvider wasNot Called }
        }

    @Test
    fun nativeSaveCanRetryWhenTheWalletEngineIsUnavailableOrReplaced() = runTest {
        val current = MutableStateFlow<Synchronizer?>(null)
        every { synchronizerProvider.synchronizer } returns current
        every { synchronizerProvider.isCurrentEngine(sdkSynchronizer) } answers { current.value === sdkSynchronizer }
        coEvery { synchronizerProvider.getSynchronizer() } coAnswers { awaitCancellation() }
        val save = SaveABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider)

        assertEquals(ABContactSaveResult.StorageFailure, save("New", "u1new", null))

        current.value = sdkSynchronizer
        coEvery { sdkSynchronizer.validateAddress("u1new") } coAnswers {
            current.value = null
            AddressType.Unified
        }
        assertEquals(ABContactSaveResult.StorageFailure, save("New", "u1new", null))
        coVerify(exactly = 0) { addressBookRepository.saveContact(any(), any(), any(), any()) }

        current.value = sdkSynchronizer
        coEvery { sdkSynchronizer.validateAddress("u1new") } throws CancellationException("SDK stopped validation")
        assertEquals(ABContactSaveResult.StorageFailure, save("New", "u1new", null))
        coVerify(exactly = 0) { addressBookRepository.saveContact(any(), any(), any(), any()) }

        coEvery { sdkSynchronizer.validateAddress("u1new") } returns AddressType.Unified
        assertEquals(ABContactSaveResult.Saved, save("New", "u1new", null))
        coVerify(exactly = 1) { addressBookRepository.saveContact("New", "u1new", null, any()) }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun contactValidationRecoversWhenWalletEngineBecomesAvailable() = runTest {
        val current = MutableStateFlow<Synchronizer?>(null)
        every { synchronizerProvider.synchronizer } returns current
        every { synchronizerProvider.isCurrentEngine(sdkSynchronizer) } answers { current.value === sdkSynchronizer }
        coEvery { sdkSynchronizer.validateAddress("u1new") } throws CancellationException("SDK stopped validation")
        val validate = ValidateZashiABContactAddressUseCase(addressBookRepository, synchronizerProvider)
        val statuses = mutableListOf<ContactAddressValidationResult?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            validate.observe(flowOf("u1new")).collect { (_, status) -> statuses.add(status) }
        }

        runCurrent()
        assertEquals(ContactAddressValidationResult.Unavailable, statuses.single())
        current.value = sdkSynchronizer
        runCurrent()
        assertEquals(2, statuses.size)
        assertEquals(ContactAddressValidationResult.Unavailable, statuses.last())
        current.value = null
        runCurrent()
        coEvery { sdkSynchronizer.validateAddress("u1new") } returns AddressType.Unified
        current.value = sdkSynchronizer
        runCurrent()
        assertEquals(ContactAddressValidationResult.Valid, statuses.last())
        current.value = null
        runCurrent()
        assertEquals(ContactAddressValidationResult.Unavailable, statuses.last())
    }

    @Test
    fun zashiContactValidationStillValidatesOrdinaryAddresses() =
        runTest {
            coEvery { sdkSynchronizer.validateAddress(any()) } returns AddressType.Unified
            val validate = ValidateZashiABContactAddressUseCase(addressBookRepository, synchronizerProvider)

            assertEquals(ContactAddressValidationResult.Valid, validate("u1new"))
            assertEquals(ContactAddressValidationResult.NotUnique, validate("u1existing"))
        }

    @Test
    fun saveRefusesAGiftCardLinkWithoutSavingOrNavigating() =
        runTest {
            val save = SaveABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider)

            GiftCardSecretFixture.all.forEach { (name, link) ->
                assertEquals(
                    ABContactSaveResult.GiftCardLinkRefused,
                    save(name = "Card", address = link, chain = null),
                    name
                )
                assertEquals(ABContactSaveResult.GiftCardLinkRefused, save("Card", link, "btc"), name)
            }
            coVerify(exactly = 0) { addressBookRepository.saveContact(any(), any(), any(), any()) }
            verify { navigationRouter wasNot Called }
        }

    @Test
    fun updateRefusesAGiftCardLinkWithoutSavingOrNavigating() =
        runTest {
            val update = UpdateABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider)

            GiftCardSecretFixture.all.forEach { (name, link) ->
                assertEquals(
                    ABContactSaveResult.GiftCardLinkRefused,
                    update(contact = existing, name = "Card", address = link, chain = "btc"),
                    name
                )
            }
            coVerify(exactly = 0) { addressBookRepository.updateContact(any(), any(), any(), any(), any()) }
            verify { navigationRouter wasNot Called }
        }

    @Test
    fun ordinaryAddressesAreSavedAndUpdatedAsBefore() =
        runTest {
            coEvery { sdkSynchronizer.validateAddress("u1new") } returns AddressType.Unified
            assertEquals(
                ABContactSaveResult.Saved,
                SaveABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider)(
                    name = "A", address = "u1new", chain = null
                )
            )
            assertEquals(
                ABContactSaveResult.Saved,
                UpdateABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider)(
                    contact = existing,
                    name = "B",
                    address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
                    chain = "btc"
                )
            )

            coVerify(exactly = 1) { addressBookRepository.saveContact("A", "u1new", null, any()) }
            coVerify(exactly = 1) {
                addressBookRepository.updateContact(existing, "B", "1BoatSLRHtKNngkdXEeobR76b53LETtpyT", "btc", any())
            }
            verify(exactly = 2) { navigationRouter.back() }
        }

    @Test
    fun invalidNetworkAddressesCannotBeSavedOrUpdated() =
        runTest {
            val save = SaveABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider)
            val update = UpdateABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider)
            listOf(
                "invalid-address" to "btc",
                "0x1111111111111111111111111111111111111111" to "btc",
                "bitcoin:1BoatSLRHtKNngkdXEeobR76b53LETtpyT" to "eth",
            ).forEach { (address, chain) ->
                assertEquals(ABContactSaveResult.InvalidAddress, save("Synthetic", address, chain))
                assertEquals(ABContactSaveResult.InvalidAddress, update(existing, "Synthetic", address, chain))
            }
            coVerify(exactly = 0) { addressBookRepository.saveContact(any(), any(), any(), any()) }
            coVerify(exactly = 0) { addressBookRepository.updateContact(any(), any(), any(), any(), any()) }
            verify { navigationRouter wasNot Called }
        }

    @Test
    fun savesAndUpdatesParsedPaymentUriAddresses() =
        runTest {
            val btc = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT"
            val evm = "0x1111111111111111111111111111111111111111"
            val save = SaveABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider)
            val update = UpdateABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider)
            assertEquals(ABContactSaveResult.Saved, save("Synthetic BTC", " bitcoin:$btc ", "btc"))
            assertEquals(ABContactSaveResult.Saved, update(existing, "Synthetic EVM", "ethereum:$evm@1", "eth"))
            coVerify(exactly = 1) { addressBookRepository.saveContact("Synthetic BTC", btc, "btc", any()) }
            coVerify(exactly = 1) { addressBookRepository.updateContact(existing, "Synthetic EVM", evm, "eth", any()) }
            verify(exactly = 2) { navigationRouter.back() }
        }

    @Test
    fun amountBearingPaymentUrisCannotBeSavedOrUpdated() =
        runTest {
            val save = SaveABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider)
            val update = UpdateABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider)
            val requests = listOf(
                "bitcoin:1BoatSLRHtKNngkdXEeobR76b53LETtpyT?amount=1" to "btc",
                "ethereum:0x1111111111111111111111111111111111111111@1?value=1e18" to "eth"
            )
            requests.forEach { (request, chain) ->
                assertEquals(ABContactSaveResult.InvalidAddress, save("Synthetic", request, chain))
                assertEquals(ABContactSaveResult.InvalidAddress, update(existing, "Synthetic", request, chain))
            }
            coVerify(exactly = 0) { addressBookRepository.saveContact(any(), any(), any(), any()) }
            coVerify(exactly = 0) { addressBookRepository.updateContact(any(), any(), any(), any(), any()) }
            verify { navigationRouter wasNot Called }
        }

    @Test
    fun renamePreservesTheStoredShortRecipientAndChangedRecipientsAreNormalized() = runTest {
        val legacy = existing.copy(contact = existing.contact.copy(address = "0x1", chain = "sui"))
        val update = UpdateABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider)

        assertEquals(ABContactSaveResult.Saved, update(legacy, "Renamed", legacy.address, "sui"))
        assertEquals(ABContactSaveResult.Saved, update(legacy, "Renamed", "0x2", "sui"))

        coVerify(exactly = 1) { addressBookRepository.updateContact(legacy, "Renamed", "0x1", "sui", any()) }
        coVerify(exactly = 1) {
            addressBookRepository.updateContact(legacy, "Renamed", "0x${"2".padStart(64, '0')}", "sui", any())
        }
    }

    @Test
    fun rejectsInvalidNamesAndNativeRecipientsBeforeContactWrites() = runTest {
        val save = SaveABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider)
        val update = UpdateABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider)
        coEvery { sdkSynchronizer.validateAddress("invalid-native") } returns AddressType.Invalid("fixture")

        assertEquals(ABContactSaveResult.InvalidName, save("   ", "invalid-native", null))
        assertEquals(ABContactSaveResult.InvalidName, update(existing, "x".repeat(33), "invalid-native", null))
        assertEquals(ABContactSaveResult.InvalidAddress, save("Alias", "invalid-native", null))
        assertEquals(ABContactSaveResult.InvalidAddress, update(existing, "Alias", "invalid-native", null))
        coVerify(exactly = 0) { addressBookRepository.saveContact(any(), any(), any(), any()) }
        coVerify(exactly = 0) { addressBookRepository.updateContact(any(), any(), any(), any(), any()) }
        verify { navigationRouter wasNot Called }

        coEvery { sdkSynchronizer.validateAddress("accepted-native") } returns AddressType.Unified
        assertEquals(ABContactSaveResult.Saved, save(" Alias ", " accepted-native ", null))
        coVerify(exactly = 1) { addressBookRepository.saveContact("Alias", "accepted-native", null, any()) }
    }

    @Test
    fun explicitZcashContactsRequireSdkApprovalBeforeValidationAndWrites() = runTest {
        val address = "u1l8xunezsvhq8fgzfl7404m450nwnd76zshscn6nfys7vyz2ywyh4cc5daaq0c7q2su5lqfh23sp7fk" +
            "f3kt27ve5948mzpfdvckzaect2jtte308mkwlycj2u0eac077wu70vqcetkxf"
        val zcash = SwapAssetTestFixture.blockchain("zec")
        val validate = ValidateSwapABContactAddressUseCase(addressBookRepository, synchronizerProvider)
        val save = SaveABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider)
        val update = UpdateABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider)
        coEvery { sdkSynchronizer.validateAddress(address) } returns AddressType.Invalid("fixture")

        assertEquals(ContactAddressValidationResult.Invalid, validate(address, zcash))
        assertEquals(ABContactSaveResult.InvalidAddress, save("Alias", address, "ZEC"))
        assertEquals(ABContactSaveResult.InvalidAddress, update(existing, "Alias", address, "zec"))
        coVerify(exactly = 0) { addressBookRepository.saveContact(any(), any(), any(), any()) }
        coVerify(exactly = 0) { addressBookRepository.updateContact(any(), any(), any(), any(), any()) }
        verify { navigationRouter wasNot Called }

        coEvery { sdkSynchronizer.validateAddress(address) } returns AddressType.Unified
        assertEquals(ContactAddressValidationResult.Valid, validate("zcash:$address", zcash))
        assertEquals(ABContactSaveResult.Saved, update(existing, "Alias", "zcash:$address", "ZEC"))
        coVerify(exactly = 1) { addressBookRepository.updateContact(existing, "Alias", address, "ZEC", any()) }
    }
}
