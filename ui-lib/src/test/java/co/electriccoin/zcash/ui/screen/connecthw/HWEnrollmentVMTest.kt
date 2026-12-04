package co.electriccoin.zcash.ui.screen.connecthw

import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.BlockHeight
import cash.z.ecc.android.sdk.SdkSynchronizer
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.LceError
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.CreateHWWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.CreateKeystoneAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.design.component.NumberTextFieldInnerState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.fixture.WalletFixture
import co.electriccoin.zcash.ui.screen.connecthw.date.HWDateArgs
import co.electriccoin.zcash.ui.screen.connecthw.date.HWDateVM
import co.electriccoin.zcash.ui.screen.connecthw.estimation.HWEstimationArgs
import co.electriccoin.zcash.ui.screen.connecthw.estimation.HWEstimationVM
import co.electriccoin.zcash.ui.screen.connecthw.height.HWHeightArgs
import co.electriccoin.zcash.ui.screen.connecthw.height.HWHeightVM
import co.electriccoin.zcash.ui.screen.connecthw.neworactive.HWNewOrActiveArgs
import co.electriccoin.zcash.ui.screen.connecthw.neworactive.HWNewOrActiveVM
import co.electriccoin.zcash.ui.screen.connectkeystone.connected.KeystoneConnectedArgs
import co.electriccoin.zcash.ui.screen.heightinfo.HeightInfoArgs
import co.electriccoin.zcash.ui.screen.scankeystone.ScanKeystoneSignInRequest
import com.keystone.module.ZcashAccounts
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The birthday screens are shared by Keystone, Ledger and the view-only import, so every case runs
 * against all three enrollments: the flow, the wiring and the validation are asserted once, and
 * only the branding each enrollment resolves to is asserted per enrollment. The new-or-active
 * question is asked by the hardware wallets only, so its cases run against those two.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HWEnrollmentVMTest {
    private val enrollments =
        listOf(
            HWWalletEnrollment.Keystone(sessionId = "fixture-session"),
            HWWalletEnrollment.Ledger,
            HWWalletEnrollment.ViewOnly,
        )

    private val hardwareEnrollments =
        listOf(
            HWWalletEnrollment.Keystone(sessionId = "fixture-session"),
            HWWalletEnrollment.Ledger,
        )

    private val viewOnlyBranding =
        HWWalletBranding(
            logo = null,
            newOrActive = null,
            enterBlockHeightManually = stringRes("Enter block height"),
            connect = stringRes("Continue"),
            enterManuallyTestTag = "VIEW_ONLY_ENTER_MANUALLY",
            connectTestTag = "VIEW_ONLY_CONTINUE",
            blockHeightFieldTestTag = "VIEW_ONLY_HEIGHT_FIELD",
            dateTitle = stringRes("First Account Transaction"),
            dateSubtitle = stringRes("Choose the approximate date of this account's first transaction."),
        )

    private val viewOnlyContent =
        mockk<ViewOnlyContent> { every { enrollmentBranding } returns viewOnlyBranding }

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @Test
    fun backCancelsTheBirthdayEstimateWithoutNavigatingToItsResult() = runTest {
        val router = mockk<NavigationRouter>(relaxed = true)
        val createAccount = mockk<CreateHWWalletAccountUseCase> {
            every { captureAction(any()) } returns { true }
            every { isReady(any()) } returns true
            every { committedBirthday(any()) } returns null
            every { actionChanges(any()) } returns flowOf(Unit)
            every { observeCommittedBirthday(any()) } returns flowOf(null)
        }
        val estimate = CompletableDeferred<BlockHeight>()
        mockkObject(SdkSynchronizer.Companion)
        try {
            coEvery { SdkSynchronizer.estimateBirthdayHeight(any(), any(), VersionInfo.NETWORK) } coAnswers {
                estimate.await()
            }
            val vm = dateVM(HWWalletEnrollment.Ledger, createAccount, router)
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
            assertNotNull(vm.state.value.content).confirmSelection { true }
            runCurrent()
            coVerify(exactly = 1) { SdkSynchronizer.estimateBirthdayHeight(any(), any(), VersionInfo.NETWORK) }
            assertNotNull(vm.state.value.content).onBack()
            estimate.complete(BlockHeight.new(ESTIMATED_HEIGHT))
            runCurrent()

            verify(exactly = 1) { router.back() }
            verify(exactly = 0) { router.forward(any()) }
        } finally {
            estimate.cancel()
            unmockkObject(SdkSynchronizer.Companion)
        }
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun theVendorNeutralEnrollmentTextsAreOneStringForBothVendors() {
        val keystone = brandingOf(HWWalletEnrollment.Keystone(sessionId = "fixture-session"), viewOnlyContent)
        val ledger = brandingOf(HWWalletEnrollment.Ledger, viewOnlyContent)
        val keystoneNewOrActive = assertNotNull(keystone.newOrActive)
        val ledgerNewOrActive = assertNotNull(ledger.newOrActive)

        assertEquals(R.string.keystone_addHWWallet_deviceQuestion, keystoneNewOrActive.deviceQuestion.resourceId())
        assertEquals(R.string.keystone_addHWWallet_deviceDesc, keystoneNewOrActive.deviceDescription.resourceId())
        assertEquals(R.string.keystone_addHWWallet_connectNew, keystoneNewOrActive.connectNewDevice.resourceId())
        assertEquals(
            R.string.keystone_addHWWallet_connectActive,
            keystoneNewOrActive.connectActiveDevice.resourceId()
        )
        assertEquals(R.string.keystone_addHWWallet_connect, keystone.connect.resourceId())
        assertEquals(R.string.keystone_addHWWallet_enterManually, keystone.enterBlockHeightManually.resourceId())

        assertEquals(keystoneNewOrActive.deviceQuestion, ledgerNewOrActive.deviceQuestion)
        assertEquals(keystoneNewOrActive.deviceDescription, ledgerNewOrActive.deviceDescription)
        assertEquals(keystoneNewOrActive.connectNewDevice, ledgerNewOrActive.connectNewDevice)
        assertEquals(keystoneNewOrActive.connectActiveDevice, ledgerNewOrActive.connectActiveDevice)
        assertEquals(keystone.enterBlockHeightManually, ledger.enterBlockHeightManually)
        assertEquals(keystone.connect, ledger.connect)
    }

    @Test
    fun theLogoAndTestTagsAreWhatActuallyDifferPerVendor() {
        val keystone = brandingOf(HWWalletEnrollment.Keystone(sessionId = "fixture-session"), viewOnlyContent)
        val ledger = brandingOf(HWWalletEnrollment.Ledger, viewOnlyContent)

        assertEquals(HWWalletEnrollmentTag.KEYSTONE_NEW_DEVICE, keystone.newOrActive?.newDeviceTestTag)
        assertEquals(HWWalletEnrollmentTag.KEYSTONE_ACTIVE_DEVICE, keystone.newOrActive?.activeDeviceTestTag)
        assertEquals(HWWalletEnrollmentTag.KEYSTONE_CONNECT_BTN, keystone.connectTestTag)
        assertEquals(HWWalletEnrollmentTag.LEDGER_NEW_DEVICE, ledger.newOrActive?.newDeviceTestTag)
        assertEquals(HWWalletEnrollmentTag.LEDGER_ACTIVE_DEVICE, ledger.newOrActive?.activeDeviceTestTag)
        assertEquals(HWWalletEnrollmentTag.LEDGER_CONNECT_BTN, ledger.connectTestTag)
        assertNotEquals(keystone.logo, ledger.logo)
    }

    @Test
    fun aViewOnlyImportTakesItsBrandingFromTheViewOnlyFeature() {
        assertSame(viewOnlyBranding, brandingOf(HWWalletEnrollment.ViewOnly, viewOnlyContent))
    }

    @Test
    fun theEnrollmentSurvivesTheRouteEncoding() {
        enrollments.forEach { enrollment ->
            val encoded = Json.encodeToString<HWWalletEnrollment>(enrollment)

            assertEquals(enrollment, HWWalletEnrollmentNavType.parseValue(encoded))
        }
    }

    @Test
    fun aViewOnlyImportNeverReachesTheNewOrActiveQuestion() =
        runTest {
            val createAccount = readyUseCase()
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            val vm = newOrActiveVM(HWWalletEnrollment.ViewOnly, createAccount, navigationRouter)
            collect { vm.state.collect { } }

            assertNull(vm.state.value.content)
            verify(exactly = 1) { navigationRouter.backToRoot() }
            coVerify(exactly = 0) { createAccount.invoke(any(), any(), any(), any()) }
        }

    @Test
    fun newDeviceImportsFromTheTipForBothVendors() =
        runTest {
            hardwareEnrollments.forEach { enrollment ->
                val createAccount = readyUseCase()
                val vm = newOrActiveVM(enrollment, createAccount)
                collect { vm.state.collect { } }

                val state = assertNotNull(vm.state.value.content)
                assertEquals(brandingOf(enrollment, viewOnlyContent).logo, state.logo)
                state.newDevice.onClick()
                runCurrent()

                coVerify(exactly = 1) { createAccount.invoke(enrollment, null, any(), any()) }
            }
        }

    @Test
    fun activeDeviceGoesToTheBirthdayQuestionForBothVendors() =
        runTest {
            hardwareEnrollments.forEach { enrollment ->
                val navigationRouter = mockk<NavigationRouter>(relaxed = true)
                val vm = newOrActiveVM(enrollment, readyUseCase(), navigationRouter)
                collect { vm.state.collect { } }

                assertNotNull(vm.state.value.content).activeDevice.onClick()

                verify(exactly = 1) { navigationRouter.forward(HWDateArgs(enrollment)) }
            }
        }

    @Test
    fun anEnrollmentThatLostWhatItNeedsReturnsToTheRootFromEveryScreen() =
        runTest {
            hardwareEnrollments.forEach { enrollment ->
                val createAccount =
                    mockk<CreateHWWalletAccountUseCase>(relaxed = true) {
                        every { captureAction(any()) } returns { true }
                        every { isReady(any()) } returns false
                        every { actionChanges(any()) } returns flowOf(Unit)
                        every { observeCommittedBirthday(any()) } returns flowOf(null)
                    }
                val navigationRouter = mockk<NavigationRouter>(relaxed = true)

                newOrActiveVM(enrollment, createAccount, navigationRouter)

                verify(exactly = 1) { navigationRouter.backToRoot() }
            }
            enrollments.forEach { enrollment ->
                val createAccount =
                    mockk<CreateHWWalletAccountUseCase>(relaxed = true) {
                        every { captureAction(any()) } returns { true }
                        every { isReady(any()) } returns false
                        every { actionChanges(any()) } returns flowOf(Unit)
                        every { observeCommittedBirthday(any()) } returns flowOf(null)
                    }
                val routers = List(3) { mockk<NavigationRouter>(relaxed = true) }

                dateVM(enrollment, createAccount, routers[0])
                estimationVM(enrollment, createAccount, routers[1])
                heightVM(enrollment, createAccount, routers[2])

                routers.forEach { verify(exactly = 1) { it.backToRoot() } }
            }
        }

    @Test
    fun theDateScreenOffersTheManualHeightRouteForBothVendors() =
        runTest {
            enrollments.forEach { enrollment ->
                val navigationRouter = mockk<NavigationRouter>(relaxed = true)
                val vm = dateVM(enrollment, readyUseCase(), navigationRouter)
                collect { vm.state.collect { } }

                val state = assertNotNull(vm.state.value.content)
                assertEquals(brandingOf(enrollment, viewOnlyContent).enterManuallyTestTag, state.secondaryButtonTestTag)
                assertNotNull(state.secondaryButton).onClick()
                state.dialogButton?.onClick?.invoke()

                verify(exactly = 1) { navigationRouter.forward(HWHeightArgs(enrollment)) }
                verify(exactly = 1) { navigationRouter.forward(HeightInfoArgs) }
            }
        }

    @Test
    fun theBirthdayScreensShowTheVendorLogoForAHardwareWalletAndNoLogoForAViewOnlyImport() =
        runTest {
            enrollments.forEach { enrollment ->
                val date = dateVM(enrollment, readyUseCase())
                val estimation = estimationVM(enrollment, readyUseCase())
                val height = heightVM(enrollment, readyUseCase())
                collect { height.state.collect { } }
                val expected =
                    when (enrollment) {
                        is HWWalletEnrollment.Keystone -> co.electriccoin.zcash.ui.design.R.drawable.image_keystone
                        HWWalletEnrollment.Ledger -> R.drawable.ic_ledger_wordmark
                        HWWalletEnrollment.ViewOnly -> null
                    }

                assertEquals(expected, assertNotNull(date.state.value.content).logo, "$enrollment date")
                assertEquals(expected, assertNotNull(estimation.state.value.content).logo, "$enrollment estimation")
                assertEquals(expected, assertNotNull(height.state.value.content).logo, "$enrollment height")
            }
        }

    @Test
    fun theEstimateCopiesTheDisplayedHeightForEveryEnrollmentWhileItsEntryIsActive() {
        enrollments.forEach { enrollment ->
            val entry = MutableStateFlow<ActiveNavigationEntry?>(ActiveNavigationEntry("estimate", null))
            val router = mockk<NavigationRouter> { every { activeEntry } returns entry }
            val copy = mockk<CopyToClipboardUseCase>(relaxed = true)
            val vm = estimationVM(enrollment, readyUseCase(), router, copy, "estimate")
            val button = assertNotNull(vm.state.value.content).copyButton

            button.onClick()
            entry.value = ActiveNavigationEntry("other", null)
            button.onClick()

            verify(exactly = 1) { copy(ESTIMATED_HEIGHT.toString()) }
        }
    }

    @Test
    fun theDateScreenTakesItsHeadingFromTheBrandingWhenItSetsOne() {
        hardwareEnrollments.forEach { enrollment ->
            val state = assertNotNull(dateVM(enrollment, readyUseCase()).state.value.content)

            assertEquals(R.string.restoreWallet_birthday_estimateDate_title, state.subtitle.resourceId())
            assertEquals(R.string.firstWalletTransactionSubtitleHWWallet, state.message.resourceId())
        }

        val viewOnly = assertNotNull(dateVM(HWWalletEnrollment.ViewOnly, readyUseCase()).state.value.content)

        assertEquals(viewOnlyBranding.dateTitle, viewOnly.subtitle)
        assertEquals(viewOnlyBranding.dateSubtitle, viewOnly.message)
        assertEquals(R.string.general_next, viewOnly.primaryButton.text.resourceId())
    }

    @Test
    fun theDateScreenStartsOnSaplingActivationForAHardwareWalletAndForAViewOnlyImport() {
        hardwareEnrollments.forEach { enrollment ->
            val selection = assertNotNull(dateVM(enrollment, readyUseCase()).state.value.content).selection

            assertEquals(WalletFixture.SAPLING_ACTIVATION_YEAR_MONTH, selection)
        }

        val selection = assertNotNull(dateVM(HWWalletEnrollment.ViewOnly, readyUseCase()).state.value.content).selection

        assertEquals(WalletFixture.SAPLING_ACTIVATION_YEAR_MONTH, selection)
    }

    @Test
    fun theEstimationScreenImportsAtTheEstimatedHeightForBothVendors() =
        runTest {
            enrollments.forEach { enrollment ->
                val createAccount = readyUseCase()
                val vm = estimationVM(enrollment, createAccount)
                collect { vm.state.collect { } }

                val state = assertNotNull(vm.state.value.content)
                assertEquals(brandingOf(enrollment, viewOnlyContent).connect, state.primaryButton.text)
                state.primaryButton.onClick()
                runCurrent()

                coVerify(exactly = 1) {
                    createAccount.invoke(enrollment, BlockHeight.new(ESTIMATED_HEIGHT), any(), any())
                }
            }
        }

    @Test
    fun theHeightScreenRefusesAnythingBelowSaplingActivationForBothVendors() =
        runTest {
            enrollments.forEach { enrollment ->
                val createAccount = readyUseCase()
                val vm = heightVM(enrollment, createAccount)
                collect { vm.state.collect { } }

                assertFalse(assertNotNull(vm.state.value.content).primaryButton.isEnabled)

                assertNotNull(vm.state.value.content).blockHeight.onValueChange(heightText("1"))
                runCurrent()
                assertFalse(assertNotNull(vm.state.value.content).primaryButton.isEnabled)

                assertNotNull(vm.state.value.content).blockHeight.onValueChange(heightText(VALID_HEIGHT))
                runCurrent()
                val valid = assertNotNull(vm.state.value.content)
                assertTrue(valid.primaryButton.isEnabled)
                val branding = brandingOf(enrollment, viewOnlyContent)
                assertEquals(branding.connectTestTag, valid.primaryButtonTestTag)
                assertEquals(branding.blockHeightFieldTestTag, valid.blockHeightFieldTestTag)

                valid.primaryButton.onClick()
                runCurrent()

                coVerify(exactly = 1) {
                    createAccount.invoke(enrollment, BlockHeight.new(VALID_HEIGHT.toLong()), any(), any())
                }
            }
        }

    @Test
    fun aSecondTapOnNewDeviceWhileImportingStartsNoSecondImport() =
        runTest {
            hardwareEnrollments.forEach { enrollment ->
                val importing = CompletableDeferred<Unit>()
                val createAccount = suspendedUseCase(importing)
                val vm = newOrActiveVM(enrollment, createAccount)
                collect { vm.state.collect { } }

                assertNotNull(vm.state.value.content).newDevice.onClick()
                runCurrent()
                val loading = assertNotNull(vm.state.value.content)
                assertFalse(loading.newDevice.isEnabled)
                loading.newDevice.onClick()
                runCurrent()

                coVerify(exactly = 1) { createAccount.invoke(enrollment, null, any(), any()) }
                importing.complete(Unit)
            }
        }

    @Test
    fun aSecondTapOnImportWhileImportingStartsNoSecondImport() =
        runTest {
            enrollments.forEach { enrollment ->
                val importing = CompletableDeferred<Unit>()
                val createAccount = suspendedUseCase(importing)
                val vm = estimationVM(enrollment, createAccount)
                collect { vm.state.collect { } }

                assertNotNull(vm.state.value.content).primaryButton.onClick()
                runCurrent()
                val loading = assertNotNull(vm.state.value.content)
                assertFalse(loading.primaryButton.isEnabled)
                loading.primaryButton.onClick()
                runCurrent()

                coVerify(exactly = 1) {
                    createAccount.invoke(enrollment, BlockHeight.new(ESTIMATED_HEIGHT), any(), any())
                }
                importing.complete(Unit)
            }
        }

    /**
     * Both taps go through the state drawn before the first one, as two taps landing in one frame
     * do, so the disabled button of the next state cannot be what stops the second import.
     */
    @Test
    fun aSecondTapOnImportAtATypedHeightStartsNoSecondImport() =
        runTest {
            enrollments.forEach { enrollment ->
                val importing = CompletableDeferred<Unit>()
                val createAccount = suspendedUseCase(importing)
                val vm = heightVM(enrollment, createAccount)
                collect { vm.state.collect { } }

                assertNotNull(vm.state.value.content).blockHeight.onValueChange(heightText(VALID_HEIGHT))
                runCurrent()
                val ready = assertNotNull(vm.state.value.content)
                ready.primaryButton.onClick()
                runCurrent()
                ready.primaryButton.onClick()
                runCurrent()

                coVerify(exactly = 1) {
                    createAccount.invoke(enrollment, BlockHeight.new(VALID_HEIGHT.toLong()), any(), any())
                }
                assertTrue(assertNotNull(vm.state.value.content).primaryButton.isLoading)
                importing.complete(Unit)
            }
        }

    @Test
    fun keystoneEnrollmentShowsDismissibleBusyStateAndCanBeRetriedExplicitly() = runTest {
        val created = mockk<Account>()
        val accountDataSource = mockk<AccountDataSource> {
            coEvery { importKeystoneAccount(any(), any(), any(), any(), null) } returns created
            coEvery { selectAccount(created) } returns Unit
        }
        val synchronizer = mockk<SynchronizerProvider>(relaxed = true)
        val router = mockk<NavigationRouter>(relaxed = true)
        val transport = WalletTransportAccess()
        val access = EditAccountFixtures.enrollmentAccess(transport = transport)
        val session = KeystoneEnrollmentSession(access)
        val accounts = mockk<ZcashAccounts>(relaxed = true) {
            every { accounts } returns listOf(mockk(relaxed = true))
        }
        val enrollment = HWWalletEnrollment.Keystone(EditAccountFixtures.startKeystone(session, accounts))
        val createAccount = CreateHWWalletAccountUseCase(
            session, CreateKeystoneAccountUseCase(accountDataSource, synchronizer, access),
            mockk(), mockk(), router,
            AppAccessSession().apply { unlock() },
        )
        val question = newOrActiveVM(enrollment, createAccount, router)
        collect { question.state.collect { } }

        val releaseBroadcast = transport.whileOperating { it.retainUntilDrain() }
        try {
            assertNotNull(question.state.value.content).newDevice.onClick()
            runCurrent()

            val busy = (question.state.value.error as LceError.BottomSheet).state
            assertEquals(stringRes(R.string.wallet_enrollment_busy_title), busy.title)
            assertNull(busy.secondaryAction)
            busy.primaryAction.onClick()
            runCurrent()
            assertNull(question.state.value.error)
            coVerify(exactly = 0) { accountDataSource.importKeystoneAccount(any(), any(), any(), any(), any()) }
            verify(exactly = 0) { synchronizer.resetSynchronizer() }
        } finally {
            releaseBroadcast()
        }

        assertNotNull(question.state.value.content).newDevice.onClick()
        runCurrent()
        coVerify(exactly = 1) { accountDataSource.importKeystoneAccount(any(), any(), any(), any(), null) }
        verify(exactly = 1) { synchronizer.resetSynchronizer() }
        verify(exactly = 1) { router.replaceFrom(ScanKeystoneSignInRequest::class, KeystoneConnectedArgs) }
    }

    @Test
    fun retryingKeystoneFromTheTipKeepsTheCommittedBirthdayAcrossBackAndOlderCallbacks() =
        runTest {
            val created = mockk<Account>()
            val accountsDataSource = mockk<AccountDataSource> {
                coEvery { importKeystoneAccount(any(), any(), any(), any(), null) } returns created
                coEvery { selectAccount(created) } throws IOException() andThen Unit
            }
            val synchronizer = mockk<SynchronizerProvider>(relaxed = true)
            val router = mockk<NavigationRouter>(relaxed = true)
            val walletEnrollment = EditAccountFixtures.enrollmentAccess()
            val session = KeystoneEnrollmentSession(walletEnrollment)
            val accounts = mockk<ZcashAccounts>(relaxed = true) {
                every { accounts } returns listOf(mockk(relaxed = true))
            }
            val enrollment = HWWalletEnrollment.Keystone(EditAccountFixtures.startKeystone(session, accounts))
            val createAccount = CreateHWWalletAccountUseCase(
                keystoneSession = session,
                createKeystoneAccount = CreateKeystoneAccountUseCase(
                    accountsDataSource,
                    synchronizer,
                    walletEnrollment,
                ),
                ledgerAccountImporter = mockk(relaxed = true),
                viewOnlyAccountImporter = mockk(relaxed = true),
                navigationRouter = router,
                appAccess = AppAccessSession().apply { unlock() },
            )
            val question = newOrActiveVM(enrollment, createAccount, router)
            val height = heightVM(enrollment, createAccount, router)
            collect { question.state.collect { } }
            collect { question.finalization.collect { } }
            collect { height.state.collect { } }
            collect { height.finalization.collect { } }
            val originalQuestion = assertNotNull(question.state.value.content)
            assertNotNull(height.state.value.content).blockHeight.onValueChange(heightText(VALID_HEIGHT))
            runCurrent()
            val originalHeight = assertNotNull(height.state.value.content)
            assertTrue(originalHeight.primaryButton.isEnabled)

            originalQuestion.newDevice.onClick()
            runCurrent()
            val failure = question.state.value.error as LceError.BottomSheet
            failure.state.onBack()
            runCurrent()
            assertTrue(createAccount.isReady(enrollment))

            originalQuestion.activeDevice.onClick()
            originalHeight.primaryButton.onClick()
            runCurrent()
            verify(exactly = 0) { router.forward(HWDateArgs(enrollment)) }
            coVerify(exactly = 1) { accountsDataSource.selectAccount(created) }

            assertNull(assertNotNull(height.finalization.value).birthday.height)
            originalHeight.onBack()
            verify(exactly = 1) { router.back() }
            val finalization = assertNotNull(question.finalization.value)
            assertNull(finalization.birthday.height)
            finalization.finish.onClick()
            runCurrent()

            coVerify(exactly = 1) { accountsDataSource.importKeystoneAccount(any(), any(), any(), any(), any()) }
            coVerify(exactly = 1) { accountsDataSource.importKeystoneAccount(any(), any(), any(), any(), null) }
            coVerify(exactly = 2) { accountsDataSource.selectAccount(created) }
            verify(exactly = 1) { router.replaceFrom(ScanKeystoneSignInRequest::class, KeystoneConnectedArgs) }
        }

    @Test
    fun replacingTheWalletWithdrawsKeystoneFinishAndAnOldTapRestartsTheScanner() = runTest {
        val created = mockk<Account>()
        val accountDataSource = mockk<AccountDataSource> {
            coEvery { importKeystoneAccount(any(), any(), any(), any(), null) } returns created
            coEvery { selectAccount(created) } throws IOException()
        }
        val router = mockk<NavigationRouter>(relaxed = true)
        val wallet = WalletWriteAccess()
        val access = EditAccountFixtures.enrollmentAccess(wallet)
        val session = KeystoneEnrollmentSession(access)
        val accounts = mockk<ZcashAccounts>(relaxed = true) {
            every { accounts } returns listOf(mockk(relaxed = true))
        }
        val enrollment = HWWalletEnrollment.Keystone(EditAccountFixtures.startKeystone(session, accounts))
        val createAccount = CreateHWWalletAccountUseCase(
            session,
            CreateKeystoneAccountUseCase(accountDataSource, mockk(relaxed = true), access),
            mockk(),
            mockk(),
            router,
            AppAccessSession().apply { unlock() },
        )
        val state = newOrActiveVM(enrollment, createAccount, router)
        collect { state.state.collect { } }
        collect { state.finalization.collect { } }
        assertNotNull(state.state.value.content).newDevice.onClick()
        runCurrent()
        val finish = assertNotNull(state.finalization.value).finish

        wallet.replaceWallet {}
        runCurrent()
        assertNull(state.finalization.value)

        finish.onClick()
        runCurrent()
        verify(exactly = 1) { router.replaceFrom(ScanKeystoneSignInRequest::class, ScanKeystoneSignInRequest) }
        coVerify(exactly = 1) { accountDataSource.importKeystoneAccount(any(), any(), any(), any(), null) }
        coVerify(exactly = 1) { accountDataSource.selectAccount(created) }
    }

    private fun suspendedUseCase(importing: CompletableDeferred<Unit>) =
        mockk<CreateHWWalletAccountUseCase>(relaxed = true) {
            every { captureAction(any()) } returns { true }
            every { isReady(any()) } returns true
            every { committedBirthday(any()) } returns null
            every { actionChanges(any()) } returns flowOf(Unit)
            every { observeCommittedBirthday(any()) } returns flowOf(null)
            coEvery { this@mockk.invoke(any(), any(), any(), any()) } coAnswers { importing.await() }
        }

    private fun heightText(amount: String) =
        NumberTextFieldInnerState.fromAmount(amount.toBigDecimal())

    private fun readyUseCase() =
        mockk<CreateHWWalletAccountUseCase>(relaxed = true) {
            every { captureAction(any()) } returns { true }
            every { isReady(any()) } returns true
            every { committedBirthday(any()) } returns null
            every { actionChanges(any()) } returns flowOf(Unit)
            every { observeCommittedBirthday(any()) } returns flowOf(null)
            coEvery { this@mockk.invoke(any(), any(), any(), any()) } returns Unit
        }

    private fun newOrActiveVM(
        enrollment: HWWalletEnrollment,
        createAccount: CreateHWWalletAccountUseCase,
        navigationRouter: NavigationRouter = mockk(relaxed = true),
    ) = HWNewOrActiveVM(
        args = HWNewOrActiveArgs(enrollment),
        createHWWalletAccount = createAccount,
        navigationRouter = navigationRouter,
        errorStateMapper = errorStateMapper(),
        viewOnlyContent = viewOnlyContent,
    )

    private fun dateVM(
        enrollment: HWWalletEnrollment,
        createAccount: CreateHWWalletAccountUseCase,
        navigationRouter: NavigationRouter = mockk(relaxed = true),
    ) = HWDateVM(
        args = HWDateArgs(enrollment),
        createHWWalletAccount = createAccount,
        navigationRouter = navigationRouter,
        application = mockk(relaxed = true),
        errorStateMapper = errorStateMapper(),
        viewOnlyContent = viewOnlyContent,
    )

    private fun estimationVM(
        enrollment: HWWalletEnrollment,
        createAccount: CreateHWWalletAccountUseCase,
        navigationRouter: NavigationRouter = mockk(relaxed = true),
        copyToClipboard: CopyToClipboardUseCase = mockk(),
        sourceEntryId: String? = null,
    ) = HWEstimationVM(
        args = HWEstimationArgs(enrollment, ESTIMATED_HEIGHT),
        createHWWalletAccount = createAccount,
        navigationRouter = navigationRouter,
        errorStateMapper = errorStateMapper(),
        copyToClipboard = copyToClipboard,
        viewOnlyContent = viewOnlyContent,
        sourceEntryId = sourceEntryId,
    )

    private fun heightVM(
        enrollment: HWWalletEnrollment,
        createAccount: CreateHWWalletAccountUseCase,
        navigationRouter: NavigationRouter = mockk(relaxed = true),
    ) = HWHeightVM(
        args = HWHeightArgs(enrollment),
        createHWWalletAccount = createAccount,
        navigationRouter = navigationRouter,
        errorStateMapper = errorStateMapper(),
        viewOnlyContent = viewOnlyContent,
    )

    private fun errorStateMapper() =
        ErrorMapperUseCase(
            reportAccess = mockk(relaxed = true),
            sendEmail = mockk(relaxed = true),
            viewOnlyContent = mockk(relaxed = true),
        )

    private fun TestScope.collect(block: suspend CoroutineScope.() -> Unit) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { block() }
    }

    private fun StringResource.resourceId(): Int = (this as StringResource.ByResource).resource
}

private const val ESTIMATED_HEIGHT = 2_500_000L

private const val VALID_HEIGHT = "2500000"
