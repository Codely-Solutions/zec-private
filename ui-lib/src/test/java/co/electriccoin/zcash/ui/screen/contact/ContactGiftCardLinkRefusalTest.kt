package co.electriccoin.zcash.ui.screen.contact

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapBlockchain
import co.electriccoin.zcash.ui.common.model.navigationIdentity
import co.electriccoin.zcash.ui.common.provider.BlockchainProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.GiftCardSecretFixture
import co.electriccoin.zcash.ui.common.usecase.ABContactSaveResult
import co.electriccoin.zcash.ui.common.usecase.ContactAddressValidationResult
import co.electriccoin.zcash.ui.common.usecase.ContactMutationAccess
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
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
    private val contactAccess = ContactMutationAccess(
        navigationRouter, AppAccessSession().apply { unlock() }, WalletWriteAccess()
    )
    private val blockchainProvider = mockk<BlockchainProvider> { every { getZcashBlockchain() } returns zcash }
    private val sdk = mockk<Synchronizer> {
        coEvery { validateAddress(any()) } returns AddressType.Unified
    }
    private val synchronizerProvider = mockk<SynchronizerProvider> {
        every { synchronizer } returns MutableStateFlow(sdk)
        every { isCurrentEngine(sdk) } returns true
    }

    private val validateZashiAddress =
        mockk<ValidateZashiABContactAddressUseCase> {
            coEvery { this@mockk(any(), any()) } returns ContactAddressValidationResult.Valid
            every { observe(any(), any(), any()) } answers {
                val requireOriginal = thirdArg<Boolean>()
                combine(firstArg(), secondArg()) { address: String, contact: EnhancedABContact? ->
                    val canValidate = address.isNotEmpty() && (!requireOriginal || contact != null)
                    address to address.takeIf { canValidate }?.let { this@mockk(it, contact) }
                }
            }
        }

    private val validateSwapAddress =
        mockk<ValidateSwapABContactAddressUseCase> {
            coEvery { this@mockk(any(), any(), any()) } returns ContactAddressValidationResult.Valid
            every { observe(any(), any(), any(), any()) } answers {
                val requireOriginal = arg<Boolean>(3)
                combine(firstArg(), secondArg(), thirdArg()) {
                    address: String, blockchain: SwapBlockchain?, contact: EnhancedABContact? ->
                    val canValidate = address.isNotEmpty() && (!requireOriginal || contact != null)
                    address.takeIf { canValidate }?.let { this@mockk(it, blockchain, contact) }
                }
            }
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
                    saveABContact = SaveABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider),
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
    fun aGenericContactCannotSubmitUntilItHasAChain() = runTest {
        coEvery { validateZashiAddress(any(), any()) } returns ContactAddressValidationResult.Invalid
        val vm = AddGenericABContactVM(
            args = AddGenericABContactArgs(address = null),
            blockchainProvider = blockchainProvider,
            validateZashiABContactAddress = validateZashiAddress,
            validateSwapABContactAddress = validateSwapAddress,
            validateGenericABContactName = validateName,
            saveABContact = SaveABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider),
            navigationRouter = navigationRouter,
            navigateToSelectSwapBlockchain = mockk(relaxed = true),
        )
        val state = observe(vm.state)
        state().walletAddress.onValueChange("invalid-destination")
        state().contactName.onValueChange("Synthetic")
        runCurrent()

        assertFalse(state().positiveButton.isEnabled)
        state().positiveButton.onClick()
        runCurrent()

        coVerify(exactly = 0) { addressBookRepository.saveContact(any(), any(), any(), any()) }
    }

    @Test
    fun updatingAContactWithAGiftCardLinkShowsTheRefusal() =
        runTest {
            val getContact =
                mockk<GetABContactByIdUseCase> { coEvery { this@mockk(any()) } returns existing }
            val vm = editor(UpdateABContactByIdentityArgs(existing.contact.navigationIdentity), getContact)
            val state = observe(vm.state)
            state().walletAddress.onValueChange(GiftCardSecretFixture.LINK)
            runCurrent()

            state().positiveButton.onClick()
            runCurrent()

            assertRefused(state())
            coVerify(exactly = 0) { addressBookRepository.updateContact(any(), any(), any(), any(), any()) }
        }

    @Test
    fun aRestoredLegacyEditOffersBackWithoutSelectingAnotherContact() = runTest {
        val lookup = mockk<GetABContactByIdUseCase>()
        val vm = editor(UpdateGenericABContactArgs(existing.address, null), lookup)
        val state = observe(vm.state)

        assertFalse(state().positiveButton.isEnabled)
        assertFalse(requireNotNull(state().negativeButton).isEnabled)
        val dialog = requireNotNull(vm.dialogState.value)
        assertEquals(stringRes(R.string.contact_error_unavailable_title), dialog.title)
        dialog.positive.onClick()
        verify(exactly = 1) { navigationRouter.back() }
        coVerify(exactly = 0) { lookup(any()) }
    }

    @Test
    fun editsToAnExplicitZecContactPreserveItsStoredChain() = runTest {
        val original = existing.copy(
            contact = existing.contact.copy(chain = "ZEC"),
            blockchain = zcash.copy(chainTicker = "ZEC"),
        )
        val lookup = mockk<GetABContactByIdUseCase> { coEvery { this@mockk(any()) } returns original }
        val update = mockk<UpdateABContactUseCase> {
            coEvery { this@mockk(any(), any(), any(), any(), displayedPermit = any()) } returnsMany
                listOf(ABContactSaveResult.StorageFailure, ABContactSaveResult.Saved)
        }
        val vm = editor(UpdateABContactByIdentityArgs(original.contact.navigationIdentity), lookup, update)
        val state = observe(vm.state)
        state().contactName.onValueChange("Renamed")
        runCurrent()
        assertTrue(state().positiveButton.isEnabled)
        state().positiveButton.onClick()
        runCurrent()

        coVerify(exactly = 1) { update(original, "Renamed", original.address, "ZEC", displayedPermit = any()) }

        state().walletAddress.onValueChange("u1changed")
        runCurrent()
        assertTrue(state().positiveButton.isEnabled)
        state().positiveButton.onClick()
        runCurrent()

        coVerify(exactly = 1) { update(original, "Renamed", "u1changed", "ZEC", displayedPermit = any()) }
    }

    @Test
    fun theEditorLeftOpenAfterSavingCannotDeleteTheOldRecord() = runTest {
        coEvery { validateZashiAddress(existing.address, null) } returns ContactAddressValidationResult.NotUnique
        val lookup = mockk<GetABContactByIdUseCase> { coEvery { this@mockk(any()) } returns existing }
        val update = mockk<UpdateABContactUseCase> {
            coEvery {
                this@mockk(any(), any(), any(), any(), displayedPermit = any())
            } returns ABContactSaveResult.Saved
        }
        val vm = editor(UpdateABContactByIdentityArgs(existing.contact.navigationIdentity), lookup, update)
        val state = observe(vm.state)
        val oldDelete = requireNotNull(state().negativeButton)
        state().contactName.onValueChange("Renamed")
        runCurrent()
        state().positiveButton.onClick()
        runCurrent()

        assertEquals(stringRes(R.string.contact_saved), state().title)
        assertFalse(state().walletAddress.isEnabled)
        assertEquals(null, state().walletAddress.error)
        assertEquals(null, state().negativeButton)
        coVerify(exactly = 0) { validateZashiAddress(existing.address, null) }
        oldDelete.onClick()
        assertEquals(null, vm.dialogState.value)
    }

    @Test
    fun aConfirmationFromAnEndedContactVisitCannotDelete() = runTest {
        val lookup = mockk<GetABContactByIdUseCase> { coEvery { this@mockk(any()) } returns existing }
        val delete = mockk<DeleteABContactUseCase>(relaxed = true)
        val vm = editor(UpdateABContactByIdentityArgs(existing.contact.navigationIdentity), lookup, delete = delete)
        runCurrent()
        var visitIsCurrent = true
        vm.onDeleteButtonClick { visitIsCurrent }
        val confirm = requireNotNull(vm.dialogState.value).positive.onClick

        visitIsCurrent = false
        confirm()
        runCurrent()

        coVerify(exactly = 0) { delete(any(), any(), any()) }
    }

    @Test
    fun aPendingEditRejectsQueuedInputAndShowsTheSavedDraft() = runTest {
        val finishSave = CompletableDeferred<ABContactSaveResult>()
        val lookup = mockk<GetABContactByIdUseCase> { coEvery { this@mockk(any()) } returns existing }
        val update = mockk<UpdateABContactUseCase> {
            coEvery { this@mockk(any(), any(), any(), any(), displayedPermit = any()) } coAnswers { finishSave.await() }
        }
        val vm = editor(UpdateABContactByIdentityArgs(existing.contact.navigationIdentity), lookup, update)
        val state = observe(vm.state)
        val draft = state()
        draft.contactName.onValueChange("Renamed")
        runCurrent()
        state().positiveButton.onClick()
        runCurrent()

        assertTrue(state().positiveButton.isLoading)
        assertFalse(state().contactName.isEnabled)
        assertFalse(state().walletAddress.isEnabled)
        draft.contactName.onValueChange("Unsaved")
        draft.walletAddress.onValueChange("unsaved-recipient")
        runCurrent()
        finishSave.complete(ABContactSaveResult.Saved)
        runCurrent()

        assertEquals(stringRes(R.string.contact_saved), state().title)
        assertEquals(stringRes("Renamed"), state().contactName.value)
        assertEquals(stringRes(existing.address), state().walletAddress.value)
        coVerify(exactly = 1) { update(existing, "Renamed", existing.address, any(), displayedPermit = any()) }
    }

    @Test
    fun anExplicitNativeContactKeepsItsPickerAndShowsWalletValidationRecovery() = runTest {
        val contact = existing.copy(contact = existing.contact.copy(chain = "zec"), blockchain = zcash)
        val result = MutableStateFlow<ContactAddressValidationResult>(ContactAddressValidationResult.Unavailable)
        every { validateSwapAddress.observe(any(), any(), any(), any()) } returns result
        val lookup = mockk<GetABContactByIdUseCase> { coEvery { this@mockk(any()) } returns contact }
        val update = mockk<UpdateABContactUseCase>(relaxed = true)
        val vm = editor(UpdateABContactByIdentityArgs(contact.contact.navigationIdentity), lookup, update)
        val state = observe(vm.state)

        assertTrue(state().chain?.isEnabled == true)
        assertEquals(stringRes(R.string.contact_error_addressCheckUnavailable), state().walletAddress.error)
        assertFalse(state().positiveButton.isEnabled)
        state().walletAddress.onValueChange("u1new")
        runCurrent()
        assertEquals(zcash.chainName, state().chain?.text)

        result.value = ContactAddressValidationResult.Valid
        runCurrent()
        assertEquals(null, state().walletAddress.error)
        assertTrue(state().positiveButton.isEnabled)
    }

    @Test
    fun nativeToExternalClassificationResumesAfterWalletRecovery() = runTest {
        val result = MutableStateFlow<ContactAddressValidationResult>(ContactAddressValidationResult.Unavailable)
        every { validateZashiAddress.observe(any(), any(), any()) } answers {
            val addresses = firstArg<Flow<String>>()
            combine(addresses, result) { address, status -> address to status }
        }
        val lookup = mockk<GetABContactByIdUseCase> { coEvery { this@mockk(any()) } returns existing }
        val update = mockk<UpdateABContactUseCase>(relaxed = true)
        val vm = editor(UpdateABContactByIdentityArgs(existing.contact.navigationIdentity), lookup, update)
        val state = observe(vm.state)
        state().walletAddress.onValueChange("synthetic-external-address")
        runCurrent()
        assertEquals(zcash.chainName, state().chain?.text)
        assertEquals(stringRes(R.string.contact_error_addressCheckUnavailable), state().walletAddress.error)
        assertFalse(state().positiveButton.isEnabled)

        result.value = ContactAddressValidationResult.Invalid
        runCurrent()

        assertTrue(state().chain?.isEnabled == true)
        assertEquals(null, state().chain?.text)
        assertFalse(state().positiveButton.isEnabled)
    }

    @Test
    fun anExternalContactExplainsUnavailableClassificationAndAllowsNetworkReselection() = runTest {
        val network = SwapAssetTestFixture.blockchain("eth")
        val oldAddress = "0x" + "1".repeat(40)
        val newAddress = "0x" + "2".repeat(40)
        val contact = existing.copy(
            contact = existing.contact.copy(address = oldAddress, chain = "eth"),
            blockchain = network,
        )
        every { validateZashiAddress.observe(any(), any(), any()) } answers {
            firstArg<Flow<String>>().map { address ->
                val validation = if (address == newAddress) {
                    ContactAddressValidationResult.Unavailable
                } else {
                    ContactAddressValidationResult.Invalid
                }
                address to validation
            }
        }
        val select = mockk<NavigateToSelectSwapBlockchainUseCase> { coEvery { this@mockk() } returns network }
        val lookup = mockk<GetABContactByIdUseCase> { coEvery { this@mockk(any()) } returns contact }
        val vm = editor(UpdateABContactByIdentityArgs(contact.contact.navigationIdentity), lookup, select = select)
        val state = observe(vm.state)
        state().walletAddress.onValueChange(newAddress)
        runCurrent()

        assertEquals(network.chainName, state().chain?.text)
        assertEquals(stringRes(R.string.contact_error_addressCheckUnavailable), state().walletAddress.error)
        assertFalse(state().positiveButton.isEnabled)

        requireNotNull(state().chain).onClick()
        runCurrent()

        assertEquals(null, state().walletAddress.error)
        assertTrue(state().positiveButton.isEnabled)
    }

    @Test
    fun aCancelledEditKeepsTheDraftAvailableForRetry() = runTest {
        val pendingUpdate = CompletableDeferred<ABContactSaveResult>()
        val lookup = mockk<GetABContactByIdUseCase> { coEvery { this@mockk(any()) } returns existing }
        val update = mockk<UpdateABContactUseCase> {
            coEvery { this@mockk(any(), any(), any(), any(), displayedPermit = any()) } coAnswers {
                pendingUpdate.await()
            }
        }
        val vm = editor(UpdateABContactByIdentityArgs(existing.contact.navigationIdentity), lookup, update)
        val state = observe(vm.state)
        state().contactName.onValueChange("Renamed")
        runCurrent()
        state().positiveButton.onClick()
        runCurrent()
        assertTrue(state().positiveButton.isLoading)

        pendingUpdate.cancel()
        runCurrent()

        assertFalse(state().positiveButton.isLoading)
        assertTrue(state().positiveButton.isEnabled)
        assertEquals(stringRes("Renamed"), state().contactName.value)
        coEvery { update(any(), any(), any(), any(), displayedPermit = any()) } returns ABContactSaveResult.Saved
        state().positiveButton.onClick()
        runCurrent()
        assertEquals(stringRes(R.string.contact_saved), state().title)
    }

    @Test
    fun aQueuedSaveWaitsForTheCurrentAddressToBeClassified() = runTest {
        val address = "synthetic-external-recipient"
        val classification = CompletableDeferred<ContactAddressValidationResult>()
        coEvery { validateZashiAddress(address, existing) } coAnswers { classification.await() }
        val lookup = mockk<GetABContactByIdUseCase> { coEvery { this@mockk(any()) } returns existing }
        val update = mockk<UpdateABContactUseCase>(relaxed = true)
        val vm = editor(UpdateABContactByIdentityArgs(existing.contact.navigationIdentity), lookup, update)
        val state = observe(vm.state)
        state().contactName.onValueChange("Renamed")
        runCurrent()
        val formerSave = state().positiveButton
        assertTrue(formerSave.isEnabled)

        state().walletAddress.onValueChange(address)
        formerSave.onClick()
        runCurrent()
        assertFalse(state().positiveButton.isEnabled)
        coVerify(exactly = 0) { update(any(), any(), any(), any(), displayedPermit = any()) }

        classification.complete(ContactAddressValidationResult.Invalid)
        runCurrent()
        assertTrue(state().chain?.isEnabled == true)
        assertFalse(state().positiveButton.isEnabled)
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
                    saveABContact = SaveABContactUseCase(addressBookRepository, contactAccess, synchronizerProvider),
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

    /** Keeps [flow] collected for the rest of the test, and returns a reader of its current, non-null state. */
    private fun TestScope.observe(flow: StateFlow<ABContactState?>): () -> ABContactState {
        backgroundScope.launch { flow.collect {} }
        runCurrent()
        return { requireNotNull(flow.value) }
    }

    private fun editor(
        args: UpdateABContactTarget,
        lookup: GetABContactByIdUseCase,
        update: UpdateABContactUseCase = UpdateABContactUseCase(
            addressBookRepository,
            contactAccess,
            synchronizerProvider,
        ),
        delete: DeleteABContactUseCase = mockk(relaxed = true),
        select: NavigateToSelectSwapBlockchainUseCase = mockk(relaxed = true),
    ) = UpdateGenericABContactVM(
        blockchainProvider = blockchainProvider,
        args = args,
        validateGenericABContactName = validateName,
        updateContact = update,
        deleteContact = delete,
        getContactByAddress = lookup,
        navigationRouter = navigationRouter,
        navigateToSelectSwapBlockchain = select,
        validateZashiABContactAddress = validateZashiAddress,
        validateSwapABContactAddress = validateSwapAddress,
    )

    private fun assertRefused(state: ABContactState) {
        assertEquals(stringRes(R.string.contact_error_giftCardLink), state.walletAddress.error)
        assertFalse(state.positiveButton.isLoading, "the save button stops loading")
        assertFalse(state.positiveButton.isEnabled, "the refused link cannot be saved again")
        verify(exactly = 0) { navigationRouter.back() }
    }
}
