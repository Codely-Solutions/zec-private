package co.electriccoin.zcash.ui.screen.contact

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.provider.BlockchainProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.GiftCardSecretFixture
import co.electriccoin.zcash.ui.common.usecase.ContactAddressValidationResult
import co.electriccoin.zcash.ui.common.usecase.DeleteABContactUseCase
import co.electriccoin.zcash.ui.common.usecase.GetABContactByIdUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSelectSwapBlockchainUseCase
import co.electriccoin.zcash.ui.common.usecase.SaveABContactUseCase
import co.electriccoin.zcash.ui.common.usecase.UpdateABContactUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateContactNameResult
import co.electriccoin.zcash.ui.common.usecase.ValidateGenericABContactNameUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateSwapABContactAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateZashiABContactAddressUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * A gift card link pasted into a contact's address and saved before the screen's own validation has caught up with
 * it: the save and update use cases refuse it, and the screen shows why, stops loading and stays, instead of crashing
 * with the refusal. The validators here answer as they would before catching up, so only the use cases' own guard
 * stands between the link and the address book.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ContactGiftCardLinkRefusalTest {
    private val zcash = SwapAssetTestFixture.blockchain("zec")
    private val zecAddress = "u1l8xunezsvhq8fgzfl7404m450nwnd76zshscn6nfys7vyz2ywyh4cc5daaq0c7q2su5lqfh23sp7fk" +
        "f3kt27ve5948mzpfdvckzaect2jtte308mkwlycj2u0eac077wu70vqcetkxf"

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

    private val addressBookRepository = mockk<AddressBookRepository>(relaxed = true)
    private val navigationRouter = mockk<NavigationRouter>(relaxed = true)
    private val blockchainProvider = mockk<BlockchainProvider> { every { getZcashBlockchain() } returns zcash }

    private val validateZashiAddress =
        mockk<ValidateZashiABContactAddressUseCase> {
            coEvery { this@mockk(any(), any()) } returns ContactAddressValidationResult.Valid
        }

    private val validateSwapAddress =
        mockk<ValidateSwapABContactAddressUseCase> {
            every { observe(any(), any(), any()) } returns flowOf(ContactAddressValidationResult.Valid)
        }

    private val validateName =
        mockk<ValidateGenericABContactNameUseCase> {
            coEvery { this@mockk(any(), any()) } returns ValidateContactNameResult.Valid
        }

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun addingAContactWithAGiftCardLinkShowsTheRefusal() =
        runTest {
            val vm =
                AddGenericABContactVM(
                    args = AddGenericABContactArgs(address = null),
                    blockchainProvider = blockchainProvider,
                    validateZashiABContactAddress = validateZashiAddress,
                    validateSwapABContactAddress = validateSwapAddress,
                    validateGenericABContactName = validateName,
                    saveABContact = SaveABContactUseCase(addressBookRepository, navigationRouter, mockk()),
                    navigationRouter = navigationRouter,
                    navigateToSelectSwapBlockchain = mockk(relaxed = true)
                )
            val state = observe(vm.state)
            state().walletAddress.onValueChange(GiftCardSecretFixture.LINK)
            state().contactName.onValueChange("Card")
            runCurrent()

            state().positiveButton.onClick()
            runCurrent()

            assertRefused(state())
            coVerify(exactly = 0) { addressBookRepository.saveContact(any(), any(), any(), any()) }
        }

    @Test
    fun updatingAContactWithAGiftCardLinkShowsTheRefusal() =
        runTest {
            val getContact =
                mockk<GetABContactByIdUseCase> { coEvery { this@mockk(any(), any()) } returns existing }
            val vm =
                UpdateGenericABContactVM(
                    blockchainProvider = blockchainProvider,
                    args = UpdateGenericABContactArgs(address = existing.address, chain = null),
                    validateGenericABContactName = validateName,
                    updateContact = UpdateABContactUseCase(addressBookRepository, navigationRouter, mockk()),
                    deleteContact = mockk<DeleteABContactUseCase>(relaxed = true),
                    getContactByAddress = getContact,
                    navigationRouter = navigationRouter,
                    navigateToSelectSwapBlockchain = mockk<NavigateToSelectSwapBlockchainUseCase>(relaxed = true),
                    validateZashiABContactAddress = validateZashiAddress,
                    validateSwapABContactAddress = validateSwapAddress
                )
            val state = observe(vm.state)
            state().walletAddress.onValueChange(GiftCardSecretFixture.LINK)
            runCurrent()

            state().positiveButton.onClick()
            runCurrent()

            assertRefused(state())
            coVerify(exactly = 0) { addressBookRepository.updateContact(any(), any(), any(), any(), any()) }
        }

    @Test
    fun addingAContactWaitsForStorageAndCanRetryTheSameFormAfterFailure() =
        runTest {
            val allowWrite = CompletableDeferred<Unit>()
            coEvery { addressBookRepository.saveContact(any(), any(), any(), any()) } coAnswers {
                allowWrite.await()
                throw IOException("Synthetic contact write failure")
            }
            val vm =
                AddGenericABContactVM(
                    args = AddGenericABContactArgs(address = null),
                    blockchainProvider = blockchainProvider,
                    validateZashiABContactAddress = validateZashiAddress,
                    validateSwapABContactAddress = validateSwapAddress,
                    validateGenericABContactName = validateName,
                    saveABContact = SaveABContactUseCase(addressBookRepository, navigationRouter, mockk()),
                    navigationRouter = navigationRouter,
                    navigateToSelectSwapBlockchain = mockk(relaxed = true)
                )
            val state = observe(vm.state)
            state().walletAddress.onValueChange("synthetic-destination")
            state().contactName.onValueChange("Synthetic")
            runCurrent()
            state().positiveButton.onClick()
            runCurrent()

            assertTrue(state().positiveButton.isLoading)
            verify(exactly = 0) { navigationRouter.back() }
            allowWrite.complete(Unit)
            runCurrent()

            assertFalse(state().positiveButton.isLoading)
            assertTrue(state().positiveButton.isEnabled)
            assertEquals(stringRes(R.string.contact_error_saveFailed), state().operationError)
            assertEquals(stringRes("synthetic-destination"), state().walletAddress.value)
            verify(exactly = 0) { navigationRouter.back() }

            coEvery { addressBookRepository.saveContact(any(), any(), any(), any()) } returns Unit
            state().positiveButton.onClick()
            runCurrent()
            verify(exactly = 1) { navigationRouter.back() }
        }

    @Test
    fun editingExplicitZecContactPreservesItsNetworkAndRechecksTheReadyWallet() = runTest {
        val address = zecAddress
        val explicit = existing.copy(
            contact = existing.contact.copy(address = address, chain = "ZEC"),
            blockchain = zcash,
        )
        val engine = mockk<Synchronizer> { coEvery { validateAddress(address) } returns AddressType.Unified }
        val engines = MutableStateFlow<Synchronizer?>(null)
        val sdk = mockk<SynchronizerProvider> {
            every { synchronizer } returns engines
            every { isCurrentSynchronizer(engine) } answers { engines.value === engine }
        }
        every { addressBookRepository.contacts } returns MutableStateFlow(listOf(explicit))
        val vm = UpdateGenericABContactVM(
            blockchainProvider = blockchainProvider,
            args = UpdateGenericABContactArgs(address = address, chain = "ZEC"),
            validateGenericABContactName = validateName,
            updateContact = UpdateABContactUseCase(addressBookRepository, navigationRouter, sdk),
            deleteContact = mockk(relaxed = true),
            getContactByAddress = mockk { coEvery { this@mockk(any(), any()) } returns explicit },
            navigationRouter = navigationRouter,
            navigateToSelectSwapBlockchain = mockk(relaxed = true),
            validateZashiABContactAddress = validateZashiAddress,
            validateSwapABContactAddress = ValidateSwapABContactAddressUseCase(addressBookRepository, sdk),
        )
        val state = observe(vm.state)
        state().contactName.onValueChange("Renamed")
        runCurrent()
        assertEquals(stringRes(R.string.contact_error_addressCheckUnavailable), state().walletAddress.error)
        assertFalse(state().positiveButton.isEnabled)

        engines.value = engine
        runCurrent()
        assertTrue(state().positiveButton.isEnabled)
        state().positiveButton.onClick()
        runCurrent()

        coVerify(exactly = 1) { addressBookRepository.updateContact(explicit, "Renamed", address, "ZEC", any()) }
        coVerify(atLeast = 2) { engine.validateAddress(address) }
    }

    @Test
    fun anExplicitZecContactCanBeChangedToAnotherNetwork() = runTest {
        val explicit = existing.copy(
            contact = existing.contact.copy(address = zecAddress, chain = "zec"),
            blockchain = zcash,
        )
        val btc = SwapAssetTestFixture.blockchain("btc")
        val replacement = "1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa"
        val engine = mockk<Synchronizer> { coEvery { validateAddress(zecAddress) } returns AddressType.Unified }
        val sdk = mockk<SynchronizerProvider> {
            every { synchronizer } returns MutableStateFlow(engine)
            every { isCurrentSynchronizer(engine) } returns true
        }
        every { addressBookRepository.contacts } returns MutableStateFlow(listOf(explicit))
        val picker = mockk<NavigateToSelectSwapBlockchainUseCase> { coEvery { this@mockk() } returns btc }
        val vm = UpdateGenericABContactVM(
            blockchainProvider = blockchainProvider,
            args = UpdateGenericABContactArgs(address = zecAddress, chain = "zec"),
            validateGenericABContactName = validateName,
            updateContact = UpdateABContactUseCase(addressBookRepository, navigationRouter, sdk),
            deleteContact = mockk(relaxed = true),
            getContactByAddress = mockk { coEvery { this@mockk(any(), any()) } returns explicit },
            navigationRouter = navigationRouter,
            navigateToSelectSwapBlockchain = picker,
            validateZashiABContactAddress = validateZashiAddress,
            validateSwapABContactAddress = ValidateSwapABContactAddressUseCase(addressBookRepository, sdk),
        )
        val state = observe(vm.state)
        state().walletAddress.onValueChange(replacement)
        runCurrent()
        assertFalse(state().positiveButton.isEnabled)
        val chain = requireNotNull(state().chain)
        assertTrue(chain.isEnabled)
        chain.onClick()
        runCurrent()
        assertTrue(state().positiveButton.isEnabled)
        state().positiveButton.onClick()
        runCurrent()
        coVerify(exactly = 1) {
            addressBookRepository.updateContact(explicit, explicit.name, replacement, "btc", any())
        }
    }

    /** Keeps [flow] collected for the rest of the test, and returns a reader of its current, non-null state. */
    private fun TestScope.observe(flow: StateFlow<ABContactState?>): () -> ABContactState {
        backgroundScope.launch { flow.collect {} }
        runCurrent()
        return { requireNotNull(flow.value) }
    }

    private fun assertRefused(state: ABContactState) {
        assertEquals(stringRes(R.string.contact_error_giftCardLink), state.walletAddress.error)
        assertFalse(state.positiveButton.isLoading, "the save button stops loading")
        assertFalse(state.positiveButton.isEnabled, "the refused link cannot be saved again")
        verify(exactly = 0) { navigationRouter.back() }
    }
}
