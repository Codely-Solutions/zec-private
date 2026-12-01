package co.electriccoin.zcash.ui.screen.disconnect

import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.PendingNavigation
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LceError
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.usecase.DisconnectUseCase
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.screen.accountlist.AccountListArgs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import co.electriccoin.zcash.ui.design.R as UIR

/**
 * The disconnect screen serves whichever hardware vendor is selected, or the hardware wallet the
 * Wallets & Hardware screen names: it names and draws the one being removed, and the confirmed
 * disconnect deletes that account — which is also what drops a Ledger account's stored binding —
 * before selecting the software wallet again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DisconnectVMTest {
    private val defaultUuid = AccountUuid.new(ByteArray(16) { it.toByte() })
    private val sdkAccount = Account.new(defaultUuid)
    private val otherUuid = AccountUuid.new(ByteArray(16) { (it + 16).toByte() })
    private val appAccess = AppAccessSession().apply { unlock() }

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun theScreenNamesTheVendorItIsAboutToDisconnect() =
        runTest {
            val keystone = vm(MutableStateFlow(keystone(isSelected = true)))
            collect(keystone)
            assertShowsKeystone(assertNotNull(keystone.state.value.content))

            val ledger = vm(MutableStateFlow(ledger(isSelected = true)))
            collect(ledger)
            assertShowsLedger(assertNotNull(ledger.state.value.content))
        }

    @Test
    fun theConnectedCardShowsTheAccountsOwnNameAndTheScreenTitleTheVendor() =
        runTest {
            listOf(keystone(isSelected = true), ledger(isSelected = true)).forEach { account ->
                val vm = vm(MutableStateFlow(account))
                collect(vm)
                val state = assertNotNull(vm.state.value.content)

                assertEquals(account.name, state.connectedTitle)
                assertEquals(R.string.currentlyConnected, state.connectedStatus.resourceId())
            }
        }

    @Test
    fun theButtonsReadDisconnectInTitleCaseWhileTheAppBarKeepsItsOwnTitle() =
        runTest {
            val vm = vm(MutableStateFlow(keystone(isSelected = true)))
            collect(vm)
            val state = assertNotNull(vm.state.value.content)

            assertEquals(R.string.disconnectHWWallet_title, state.header.resourceId())
            assertEquals(R.string.disconnectHWWallet_button, state.disconnectButton.text.resourceId())
            assertEquals(ButtonStyle.DESTRUCTIVE1, state.disconnectButton.style)
        }

    @Test
    fun theConfirmationSheetOffersTheOutlinedDisconnectAboveCancel() =
        runTest {
            val vm = vm(MutableStateFlow(keystone(isSelected = true)))
            collect(vm)

            assertNotNull(vm.state.value.content).disconnectButton.onClick()
            runCurrent()
            val sheet = assertNotNull(assertNotNull(vm.state.value.content).confirmationDialog)

            assertEquals(R.drawable.ic_disconnect_sheet_info, sheet.icon)
            assertEquals(R.string.deleteWallet_sheet_title, sheet.title.resourceId())
            assertEquals(R.string.disconnectHWWallet_sheetDesc, sheet.message.resourceId())
            assertEquals(R.string.disconnectHWWallet_button, sheet.primaryAction.text.resourceId())
            assertEquals(ButtonStyle.DESTRUCTIVE1, sheet.primaryAction.style)
            val cancel = assertNotNull(sheet.secondaryAction)
            assertEquals(UIR.string.general_cancel, cancel.text.resourceId())
            assertEquals(ButtonStyle.PRIMARY, cancel.style)

            cancel.onClick()
            runCurrent()
            assertNull(assertNotNull(vm.state.value.content).confirmationDialog)
        }

    @Test
    fun aFailedDisconnectOffersContactSupportAboveTheTryAgainButtonThatRetries() =
        runTest {
            val account = keystone(isSelected = true)
            val disconnect =
                mockk<DisconnectUseCase> {
                    coEvery { this@mockk(account, any()) } throws IllegalStateException("boom")
                }
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            val vm = vm(MutableStateFlow(account), disconnect, navigationRouter)
            collect(vm)

            assertNotNull(vm.state.value.content).disconnectButton.onClick()
            runCurrent()
            assertNotNull(assertNotNull(vm.state.value.content).confirmationDialog).primaryAction.onClick()
            runCurrent()

            val sheet = assertIs<LceError.BottomSheet>(vm.state.value.error).state
            assertEquals(R.drawable.ic_disconnect_sheet_info, sheet.icon)
            assertEquals(R.string.disconnectHWWallet_failureTitle, sheet.title.resourceId())
            assertEquals(R.string.disconnect_hardware_wallet_error_message, sheet.message.resourceId())
            assertEquals(UIR.string.disconnectHWWallet_contactSupport, sheet.primaryAction.text.resourceId())
            assertEquals(ButtonStyle.SECONDARY, sheet.primaryAction.style)
            val tryAgain = assertNotNull(sheet.secondaryAction)
            assertEquals(UIR.string.disconnectHWWallet_tryAgain, tryAgain.text.resourceId())
            assertEquals(ButtonStyle.PRIMARY, tryAgain.style)

            tryAgain.onClick()
            runCurrent()

            coVerify(exactly = 2) { disconnect.invoke(account, any()) }
            verify(exactly = 0) { navigationRouter.backToRoot() }

            val currentFailure = assertIs<LceError.BottomSheet>(vm.state.value.error)
            val retainedRetry = assertNotNull(currentFailure.state.secondaryAction)
            appAccess.lock()
            appAccess.unlock()
            retainedRetry.onClick()
            runCurrent()
            assertNull(vm.state.value.error)
            coVerify(exactly = 2) { disconnect.invoke(account, any()) }
        }

    @Test
    fun openingOnTheSoftwareWalletGoesBack() =
        runTest {
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            vm(MutableStateFlow(zodl(isSelected = true)), navigationRouter = navigationRouter)
            runCurrent()

            verify(exactly = 1) { navigationRouter.back() }
        }

    @Test
    fun switchingTheSelectedHardwareWalletUpdatesTheScreen() =
        runTest {
            val selected = MutableStateFlow<WalletAccount?>(keystone(isSelected = true))
            val vm = vm(selected)
            collect(vm)
            assertShowsKeystone(assertNotNull(vm.state.value.content))

            selected.value = ledger(isSelected = true)
            runCurrent()

            assertShowsLedger(assertNotNull(vm.state.value.content))
        }

    @Test
    fun onlyTheCurrentDisconnectConfirmationDeletesTheLedgerAccount() =
        runTest {
            val account = ledger(isSelected = true)
            val disconnect = successfulDisconnect()
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            val vm = vm(MutableStateFlow(account), disconnect, navigationRouter)
            collect(vm)

            val screen = assertNotNull(vm.state.value.content)
            screen.disconnectButton.onClick()
            runCurrent()
            val cancelled = assertNotNull(vm.state.value.content?.confirmationDialog)
            assertNotNull(cancelled.secondaryAction).onClick()
            cancelled.primaryAction.onClick()
            screen.disconnectButton.onClick()
            runCurrent()

            val replacement = assertNotNull(vm.state.value.content?.confirmationDialog)
            cancelled.onBack()
            cancelled.primaryAction.onClick()
            runCurrent()
            coVerify(exactly = 0) { disconnect.invoke(account, any()) }

            replacement.primaryAction.onClick()
            replacement.primaryAction.onClick()
            runCurrent()

            coVerify(exactly = 1) { disconnect.invoke(account, any()) }
            verify(exactly = 1) { navigationRouter.backToRoot() }
        }

    @Test
    fun relockRetiresThePromptAndPendingDisconnectRejectsNewConfirmation() = runTest {
        val account = ledger(isSelected = true)
        val release = CompletableDeferred<Unit>()
        val disconnect = mockk<DisconnectUseCase> {
            coEvery { this@mockk.invoke(account, any()) } coAnswers {
                release.await()
                true
            }
        }
        val vm = vm(MutableStateFlow(account), disconnect)
        collect(vm)
        val screen = assertNotNull(vm.state.value.content)
        screen.disconnectButton.onClick()
        runCurrent()
        val retired = assertNotNull(vm.state.value.content?.confirmationDialog)

        appAccess.lock()
        appAccess.unlock()
        retired.primaryAction.onClick()
        runCurrent()
        assertNull(vm.state.value.content?.confirmationDialog)
        coVerify(exactly = 0) { disconnect(account, any()) }

        screen.disconnectButton.onClick()
        runCurrent()
        assertNotNull(vm.state.value.content?.confirmationDialog).primaryAction.onClick()
        runCurrent()
        assertFalse(assertNotNull(vm.state.value.content).disconnectButton.isEnabled)
        screen.disconnectButton.onClick()
        runCurrent()
        assertNull(vm.state.value.content?.confirmationDialog)
        release.complete(Unit)
        runCurrent()
        coVerify(exactly = 1) { disconnect(account, any()) }
    }

    @Test
    fun theSelectionMovingToZashiAfterDisconnectDoesNotBlankTheScreen() =
        runTest {
            val account = ledger(isSelected = true)
            val selected = MutableStateFlow<WalletAccount?>(account)
            val disconnect =
                mockk<DisconnectUseCase> {
                    coEvery { this@mockk(account, any()) } coAnswers {
                        selected.value = zodl(isSelected = true)
                        true
                    }
                }
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            val vm = vm(selected, disconnect, navigationRouter)
            collect(vm)

            assertNotNull(vm.state.value.content).disconnectButton.onClick()
            runCurrent()
            assertNotNull(
                assertNotNull(vm.state.value.content).confirmationDialog
            ).primaryAction.onClick()
            runCurrent()

            assertShowsLedger(assertNotNull(vm.state.value.content))
            verify(exactly = 1) { navigationRouter.backToRoot() }
            verify(exactly = 0) { navigationRouter.back() }
        }

    @Test
    fun aNamedHardwareWalletIsDisconnectedEvenWhileAnotherAccountIsSelected() =
        runTest {
            val zodl = zodl(isSelected = true)
            val ledger = ledger(isSelected = false).copy(sdkAccount = Account.new(otherUuid))
            val disconnect = successfulDisconnect()
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            val vm =
                vm(
                    selected = MutableStateFlow(zodl),
                    disconnect = disconnect,
                    navigationRouter = navigationRouter,
                    accounts = MutableStateFlow(listOf(zodl, ledger)),
                    args = DisconnectArgs(accountKeyId = otherUuid.toStorageKeyId()),
                )
            collect(vm)
            assertShowsLedger(assertNotNull(vm.state.value.content))

            assertNotNull(vm.state.value.content).disconnectButton.onClick()
            runCurrent()
            assertNotNull(
                assertNotNull(vm.state.value.content).confirmationDialog
            ).primaryAction.onClick()
            runCurrent()

            coVerify(exactly = 1) { disconnect.invoke(ledger, any()) }
            verify(exactly = 1) { navigationRouter.backTo(AccountListArgs::class) }
            verify(exactly = 0) { navigationRouter.backToRoot() }
            verify(exactly = 0) { navigationRouter.back() }
        }

    @Test
    fun confirmedDisconnectCompletesOnlyThroughTheOwningEntry() = runTest {
        val account = keystone(isSelected = true)
        val complete = CompletableDeferred<Unit>()
        val disconnect = mockk<DisconnectUseCase> {
            coEvery { this@mockk(account, any()) } coAnswers {
                complete.await()
                true
            }
        }
        val queue = PendingNavigation()
        val router = mockk<NavigationRouter>(relaxed = true) {
            every { pendingNavigation } returns queue
            every { activeEntry } returns MutableStateFlow(ActiveNavigationEntry("disconnect", null))
        }
        val vm = vm(MutableStateFlow(account), disconnect, router, sourceEntryId = "disconnect")
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        runCurrent()
        assertNotNull(vm.state.value.content).disconnectButton.onClick()
        runCurrent()
        assertNotNull(vm.state.value.content?.confirmationDialog).primaryAction.onClick()
        runCurrent()
        assertEquals(emptyMap(), queue.commands.value)
        complete.complete(Unit)
        runCurrent()

        assertEquals(NavigationCommand.BackToRoot, queue.commands.value.getValue("disconnect").buildCommand())
        verify(exactly = 0) { router.backToRoot() }
    }

    @Test
    fun coveringAndReturningToDisconnectRevokesTheOriginalVisit() = runTest {
        val account = keystone(isSelected = true)
        val entry = ActiveNavigationEntry("disconnect", null, routeActivation = 1)
        val active = MutableStateFlow<ActiveNavigationEntry?>(entry)
        val permit = CompletableDeferred<() -> Boolean>()
        val release = CompletableDeferred<Unit>()
        val disconnect = mockk<DisconnectUseCase> {
            coEvery { this@mockk(account, any()) } coAnswers {
                val canRemove = secondArg<() -> Boolean>()
                permit.complete(canRemove)
                release.await()
                canRemove()
            }
        }
        val router = mockk<NavigationRouter>(relaxed = true) { every { activeEntry } returns active }
        val vm = vm(MutableStateFlow(account), disconnect, router, sourceEntryId = entry.id)
        collect(vm)
        assertNotNull(vm.state.value.content).disconnectButton.onClick()
        runCurrent()
        assertNotNull(vm.state.value.content?.confirmationDialog).primaryAction.onClick()
        val approved = permit.await()
        assertTrue(approved())

        active.value = entry.copy(hostResumed = false, foregroundActivation = 2)
        assertTrue(approved())
        active.value = ActiveNavigationEntry("other", null, routeActivation = 2)
        active.value = entry.copy(routeActivation = 3)
        assertFalse(approved())
        release.complete(Unit)
        runCurrent()
        verify(exactly = 0) { router.backToRoot() }
    }

    @Test
    fun aNamedAccountThatIsMissingOrNotAHardwareWalletGoesBack() =
        runTest {
            val zodl = zodl(isSelected = true)
            listOf(DisconnectArgs(accountKeyId = defaultUuid.toStorageKeyId()), DisconnectArgs("missing"))
                .forEach { args ->
                    val navigationRouter = mockk<NavigationRouter>(relaxed = true)
                    vm(
                        selected = MutableStateFlow(keystone(isSelected = true)),
                        navigationRouter = navigationRouter,
                        accounts = MutableStateFlow(listOf(zodl)),
                        args = args,
                    )
                    runCurrent()

                    verify(exactly = 1) { navigationRouter.back() }
                }
        }

    @Test
    fun disconnectingDelegatesSelectionCleanupToAccountDeletion() = runTest {
        for (selected in listOf(true, false)) {
            val account = ledger(isSelected = selected).copy(sdkAccount = Account.new(otherUuid))
            val accounts = mockk<AccountDataSource>(relaxed = true) {
                coEvery { deleteAccountIfAuthorized(any(), any()) } answers { secondArg<() -> Boolean>()() }
            }

            disconnectUseCase(accounts)(account) { true }

            coVerify(exactly = 1) { accounts.deleteAccountIfAuthorized(account, any()) }
            coVerify(exactly = 0) { accounts.selectAccount(any<WalletAccount>()) }
            coVerify(exactly = 0) { accounts.selectAccount(any<Account>()) }
        }
    }

    @Test
    fun relockDuringBiometricCompletionPreventsRetirement() = runTest {
        val accounts = mockk<AccountDataSource>(relaxed = true)
        val biometrics = mockk<BiometricRepository> {
            coEvery { requestBiometrics(any()) } coAnswers {
                appAccess.lock()
                appAccess.unlock()
            }
        }
        val grant = appAccess.captureCurrentGrant()

        assertFalse(disconnectUseCase(accounts, biometrics)(ledger(isSelected = true), grant))
        coVerify(exactly = 0) { accounts.deleteAccountIfAuthorized(any(), any()) }
    }

    private fun disconnectUseCase(
        accountDataSource: AccountDataSource,
        biometrics: BiometricRepository = mockk(relaxed = true),
    ) =
        DisconnectUseCase(
            accountDataSource = accountDataSource,
            biometricRepository = biometrics,
            migrationAppHooks = mockk {
                coEvery { retireHardwareAccount(any(), any(), any()) } coAnswers {
                    thirdArg<suspend (() -> Boolean) -> Boolean>().invoke(secondArg())
                }
            },
        )

    private fun successfulDisconnect() = mockk<DisconnectUseCase> {
        coEvery { this@mockk(any(), any()) } returns true
    }

    private fun vm(
        selected: MutableStateFlow<WalletAccount?>,
        disconnect: DisconnectUseCase = successfulDisconnect(),
        navigationRouter: NavigationRouter = mockk(relaxed = true),
        accounts: MutableStateFlow<List<WalletAccount>?> = MutableStateFlow(null),
        args: DisconnectArgs = DisconnectArgs(),
        sourceEntryId: String? = null,
    ) = DisconnectVM(
        args = args,
        observeSelectedWalletAccount =
            mockk {
                every { this@mockk() } returns selected
                every { require() } returns selected.filterNotNull()
            },
        getWalletAccounts =
            mockk<GetWalletAccountsUseCase> {
                every { observe() } returns accounts
                every { require() } returns accounts.filterNotNull()
            },
        disconnect = disconnect,
        navigationRouter = navigationRouter,
        appAccess = appAccess,
        sourceEntryId = sourceEntryId,
        errorStateMapper =
            ErrorMapperUseCase(
                reportAccess = mockk(relaxed = true),
                sendEmail = mockk(relaxed = true),
                viewOnlyContent = mockk(relaxed = true),
            ),
    )

    private fun zodl(isSelected: Boolean = false) =
        ZodlAccount(
            sdkAccount = sdkAccount,
            unifiedAddress = "u",
            transparentAddress = "t",
            saplingAddress = "s",
            orchardBalance = null,
            saplingBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = isSelected,
        )

    private fun keystone(isSelected: Boolean = false) =
        KeystoneAccount(
            sdkAccount = sdkAccount,
            unifiedAddress = "u",
            transparentAddress = "t",
            orchardBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = isSelected,
        )

    private fun ledger(isSelected: Boolean = false) =
        LedgerAccount(
            sdkAccount = sdkAccount,
            unifiedAddress = "u",
            transparentAddress = "t",
            orchardBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = isSelected,
            deviceIdentity = "tpk0-deadbeef",
            zip32AccountIndex = Zip32AccountIndex.new(0L),
        )

    private fun assertShowsKeystone(state: DisconnectState) {
        assertEquals(R.string.deleteKeystoneTitle, state.title.resourceId())
        assertEquals(R.string.accounts_keystone, state.connectedTitle.resourceId())
        assertEquals(co.electriccoin.zcash.ui.design.R.drawable.ic_item_keystone, state.icon)
        assertEquals(R.string.connectedHWInfo, state.infoText.resourceId())
    }

    private fun assertShowsLedger(state: DisconnectState) {
        assertEquals(R.string.ledger_disconnect_title, state.title.resourceId())
        assertEquals(R.string.accounts_ledger, state.connectedTitle.resourceId())
        assertEquals(co.electriccoin.zcash.ui.design.R.drawable.ic_item_ledger, state.icon)
        assertEquals(R.string.connectedHWInfo_ledger, state.infoText.resourceId())
    }

    private fun TestScope.collect(vm: DisconnectVM) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { } }
    }

    private fun StringResource.resourceId(): Int = (this as StringResource.ByResource).resource
}
