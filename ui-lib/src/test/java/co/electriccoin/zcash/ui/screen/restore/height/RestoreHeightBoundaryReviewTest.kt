package co.electriccoin.zcash.ui.screen.restore.height

import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.SdkSynchronizer
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.CustomNavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationRouterImpl
import co.electriccoin.zcash.ui.PendingNavigation
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.ledger.LedgerAccountImporter
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.usecase.ConfirmResyncUseCase
import co.electriccoin.zcash.ui.common.usecase.CreateHWWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.CreateKeystoneAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetResyncDataFromHeightUseCase
import co.electriccoin.zcash.ui.design.R as DesignR
import co.electriccoin.zcash.ui.screen.heightinfo.HeightInfoArgs
import co.electriccoin.zcash.ui.screen.resync.date.ResyncDateArgs
import co.electriccoin.zcash.ui.screen.resync.date.ResyncDateVM
import co.electriccoin.zcash.ui.screen.resync.estimation.ResyncEstimationArgs
import co.electriccoin.zcash.ui.screen.resync.estimation.ResyncEstimationVM
import java.time.YearMonth
import co.electriccoin.zcash.ui.common.usecase.ResyncErrorMapperUseCase
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyAccountImporter
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.design.component.InnerTextFieldState
import co.electriccoin.zcash.ui.design.component.NumberTextFieldInnerState
import co.electriccoin.zcash.ui.design.component.ZashiNumberTextFieldParser
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.common.BlockHeightState
import co.electriccoin.zcash.ui.screen.common.BirthdayPickerState
import co.electriccoin.zcash.ui.screen.common.birthdayHeightOrNull
import co.electriccoin.zcash.ui.screen.connecthw.HWWalletBranding
import co.electriccoin.zcash.ui.screen.connecthw.HWWalletEnrollment
import co.electriccoin.zcash.ui.screen.connecthw.KeystoneEnrollmentSession
import co.electriccoin.zcash.ui.screen.connecthw.date.HWDateArgs
import co.electriccoin.zcash.ui.screen.connecthw.date.HWDateVM
import co.electriccoin.zcash.ui.screen.connecthw.estimation.HWEstimationArgs
import co.electriccoin.zcash.ui.screen.connecthw.height.HWHeightArgs
import co.electriccoin.zcash.ui.screen.connecthw.height.HWHeightVM
import co.electriccoin.zcash.ui.screen.resync.height.ResyncHeightVM
import co.electriccoin.zcash.ui.screen.resync.height.ResyncHeightArgs
import co.electriccoin.zcash.ui.screen.restore.tor.RestoreTorArgs
import co.electriccoin.zcash.ui.screen.restore.date.RestoreDateArgs
import co.electriccoin.zcash.ui.screen.restore.date.RestoreDateVM
import co.electriccoin.zcash.ui.screen.restore.estimation.RestoreEstimationArgs
import co.electriccoin.zcash.ui.screen.restore.estimation.RestoreEstimationVM
import co.electriccoin.zcash.ui.screen.restore.info.SeedInfo
import com.keystone.module.ZcashAccounts
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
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

@OptIn(ExperimentalCoroutinesApi::class)
class RestoreHeightBoundaryReviewTest {
    private val minimum = VersionInfo.NETWORK.saplingActivationHeight.value
    private val maximum = 4_294_967_295L
    private val target = minimum + 10_000
    private val wrapped = "18446744073709551616".toBigDecimal().add(target.toBigDecimal()).toPlainString()
    private val invalid = listOf("$target.5", wrapped, "-1", "${minimum - 1}", "${maximum + 1}", "")
    private val valid = listOf("$minimum" to minimum, "$maximum" to maximum)
    private val router = mockk<NavigationRouter>(relaxed = true)
    private val errorMapper = ErrorMapperUseCase(mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun parserRequiresAnExactIntegerInTheSupportedBirthdayRange() {
        assertEquals(wrapped.toBigDecimal(), heightText(wrapped).amount)
        assertEquals("$target.5".toBigDecimal(), heightText("$target.5").amount)
        for (input in invalid) {
            assertNull(heightText(input).birthdayHeightOrNull(), input)
        }
        assertNull(NumberTextFieldInnerState.fromAmount((-1).toBigDecimal()).birthdayHeightOrNull())
        for ((input, expected) in valid + ("$target.000" to target)) {
            assertEquals(BlockHeight.new(expected), heightText(input).birthdayHeightOrNull(), input)
        }
    }

    @Test
    fun restoreRejectsInvalidCurrentInputFromFreshAndRetainedCallbacks() = runTest {
        val vm = RestoreHeightVM(RestoreHeight(sessionId = "review-session"), router)
        observe(vm, vm.state) {
            rejectInvalidDrafts { vm.state.value }
            verify(exactly = 0) { router.forward(any()) }
            for ((input, expected) in valid) {
                submitHeight(input) { vm.state.value }
                verify(exactly = 1) {
                    router.forward(RestoreTorArgs(sessionId = "review-session", blockHeight = expected))
                }
            }
        }
    }

    @Test
    fun resyncRejectsInvalidCurrentInputBeforeRewindingTheWallet() = runTest {
        val synchronizer = mockk<Synchronizer> {
            coEvery { rewindToNearestHeight(any()) } coAnswers { firstArg() }
        }
        val provider = mockk<SynchronizerProvider>(relaxed = true) {
            coEvery { getSynchronizer() } returns synchronizer
        }
        val vm = ResyncHeightVM(
            router,
            ConfirmResyncUseCase(provider, mockk(relaxed = true), mockk(relaxed = true), router),
            ResyncErrorMapperUseCase(errorMapper),
        )
        observe(vm, vm.state) {
            rejectInvalidDrafts { assertNotNull(vm.state.value.content) }
            assertNull(vm.state.value.error)
            coVerify(exactly = 0) { provider.getSynchronizer() }
            for ((input, expected) in valid) {
                submitHeight(input) { assertNotNull(vm.state.value.content) }
                coVerify(exactly = 1) { synchronizer.rewindToNearestHeight(BlockHeight.new(expected)) }
            }
        }
    }

    @Test
    fun manualResyncHeightCancelsThePendingBirthdayEstimate() = runTest {
        val resyncDate = mockk<GetResyncDataFromHeightUseCase> {
            coEvery { this@mockk(any<BlockHeight>()) } returns YearMonth.of(2020, 4)
        }
        val estimate = CompletableDeferred<BlockHeight>()
        val date = ResyncDateVM(
            ResyncDateArgs("resync", target), router, mockk<Application>(), resyncDate,
            ResyncErrorMapperUseCase(errorMapper),
        )
        mockkObject(SdkSynchronizer.Companion)
        try {
            coEvery { SdkSynchronizer.estimateBirthdayHeight(any(), any(), VersionInfo.NETWORK) } coAnswers {
                estimate.await()
            }
            observe(date, date.state) {
                assertNotNull(date.state.value.content).confirmSelection { true }
                runCurrent()
                coVerify(exactly = 1) { SdkSynchronizer.estimateBirthdayHeight(any(), any(), VersionInfo.NETWORK) }
                assertNotNull(date.state.value.content?.secondaryButton).onClick()
                estimate.complete(BlockHeight.new(target))
                runCurrent()
                verify(exactly = 1) { router.forward(ResyncHeightArgs) }
                verify(exactly = 1) { router.forward(*anyVararg()) }
            }
        } finally {
            estimate.cancel()
            unmockkObject(SdkSynchronizer.Companion)
        }
    }

    @Test
    fun allBirthdayPickersRetireEstimatesAndStagedResultsWhenTheMonthChanges() = runTest {
        val entry = "birthday-test-entry"
        val queue = PendingNavigation()
        val scopedRouter = mockk<NavigationRouter> { every { pendingNavigation } returns queue }
        val application = mockk<Application>()
        val initial = YearMonth.of(2020, 4)
        val earlier = initial.minusMonths(1)
        val nextSelection = earlier.minusMonths(1)
        val resyncDate = mockk<GetResyncDataFromHeightUseCase> {
            coEvery { this@mockk(any<BlockHeight>()) } returns initial
        }
        val createAccount = mockk<CreateHWWalletAccountUseCase> {
            every { isReady(any()) } returns true
            every { committedBirthday(any()) } returns null
            every { actionChanges(any()) } returns flowOf(Unit)
            every { observeCommittedBirthday(any()) } returns flowOf(null)
        }
        val enrollment = HWWalletEnrollment.Ledger
        val restore = RestoreDateVM(RestoreDateArgs("restore-session"), scopedRouter, application, errorMapper, entry)
        val hardware = HWDateVM(
            HWDateArgs(enrollment), createAccount, scopedRouter, application, errorMapper, viewOnlyContent(), entry,
        )
        val resync = ResyncDateVM(
            ResyncDateArgs("resync", target), scopedRouter, application, resyncDate,
            ResyncErrorMapperUseCase(errorMapper), entry,
        )
        val earlierHeight = target - 2_000
        val pickers = listOf(
            Triple(restore, restore.state, RestoreEstimationArgs("restore-session", earlierHeight)),
            Triple(hardware, hardware.state, HWEstimationArgs(enrollment, earlierHeight)),
            Triple(resync, resync.state, ResyncEstimationArgs("resync", earlierHeight)),
        )
        mockkObject(SdkSynchronizer.Companion)
        try {
            for ((vm, flow, expected) in pickers) {
                val delayed = CompletableDeferred<BlockHeight>()
                coEvery { SdkSynchronizer.estimateBirthdayHeight(application, any(), VersionInfo.NETWORK) } coAnswers {
                    delayed.await()
                }
                observe(vm, flow) {
                    val state: () -> BirthdayPickerState = { assertNotNull(flow.value.content) }
                    state().onYearMonthChange(initial)
                    runCurrent()
                    val original = state()
                    original.confirmSelection { false }
                    runCurrent()
                    assertFalse(state().primaryButton.isLoading)
                    original.confirmSelection { true }
                    runCurrent()
                    assertTrue(state().primaryButton.isLoading)
                    original.onYearMonthChange(earlier)
                    original.confirmSelection { true }
                    delayed.complete(BlockHeight.new(target))
                    runCurrent()

                    assertEquals(earlier, state().selection)
                    assertFalse(state().primaryButton.isLoading)
                    assertNull(queue.commands.value[entry])

                    val finishingWhileDetached = CompletableDeferred<BlockHeight>()
                    coEvery { SdkSynchronizer.estimateBirthdayHeight(application, any(), VersionInfo.NETWORK) }
                        .coAnswers { finishingWhileDetached.await() }
                    var wheelsConfirmSelection = true
                    state().confirmSelection { wheelsConfirmSelection }
                    runCurrent()
                    assertTrue(state().primaryButton.isLoading)
                    wheelsConfirmSelection = false
                    finishingWhileDetached.complete(BlockHeight.new(earlierHeight))
                    runCurrent()

                    val staged = assertNotNull(queue.commands.value[entry])
                    assertTrue(staged.isStillAllowed())
                    val deliveryReady = assertNotNull(staged.deliveryReady)
                    assertFalse(deliveryReady())
                    wheelsConfirmSelection = true
                    assertTrue(deliveryReady())
                    assertEquals(listOf(expected), assertIs<NavigationCommand.Forward>(staged.buildCommand()).routes)

                    val newerEstimate = CompletableDeferred<BlockHeight>()
                    coEvery { SdkSynchronizer.estimateBirthdayHeight(application, any(), VersionInfo.NETWORK) }
                        .coAnswers { newerEstimate.await() }
                    state().confirmSelection { wheelsConfirmSelection }
                    runCurrent()
                    assertTrue(state().primaryButton.isLoading)
                    assertNull(queue.commands.value[entry])
                    assertFalse(staged.isStillAllowed())

                    newerEstimate.complete(BlockHeight.new(earlierHeight))
                    runCurrent()
                    val replacement = assertNotNull(queue.commands.value[entry])
                    assertTrue(replacement.isStillAllowed())
                    val replacementCommand = assertIs<NavigationCommand.Forward>(replacement.buildCommand())
                    assertEquals(listOf(expected), replacementCommand.routes)
                    wheelsConfirmSelection = false
                    assertFalse(assertNotNull(replacement.deliveryReady)())
                    state().onYearMonthChange(nextSelection)
                    runCurrent()
                    assertNull(queue.commands.value[entry])
                    assertFalse(replacement.isStillAllowed())
                }
            }
        } finally {
            unmockkObject(SdkSynchronizer.Companion)
        }
    }

    @Test
    fun hardwareManualEntryCancelsActiveAndStagedEstimates() = runTest {
        val source = mockk<NavBackStackEntry> { every { id } returns "hardware-picker" }
        val scoped = NavigationRouterImpl()
        val application = mockk<Application>()
        val createAccount = mockk<CreateHWWalletAccountUseCase> {
            every { isReady(any()) } returns true
            every { committedBirthday(any()) } returns null
            every { actionChanges(any()) } returns flowOf(Unit)
            every { observeCommittedBirthday(any()) } returns flowOf(null)
        }
        val enrollment = HWWalletEnrollment.Ledger
        val vm = HWDateVM(
            HWDateArgs(enrollment), createAccount, scoped, application, errorMapper, viewOnlyContent(), source.id,
        )
        val routes = mutableListOf<NavigationCommand>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            scoped.observePipeline().collect { queued ->
                val custom = assertIs<CustomNavigationCommand>(queued)
                val owned = assertIs<NavigationCommand.ForEntry>(custom.block(source))
                assertTrue(owned.isStillAllowed())
                routes.add(assertNotNull(owned.buildCommand()))
                owned.acknowledge(true)
            }
        }
        mockkObject(SdkSynchronizer.Companion)
        try {
            observe(vm, vm.state) {
                val state = { assertNotNull(vm.state.value.content) }
                val pending = scoped.pendingNavigation.commands
                val manual: NavigationCommand = NavigationCommand.Forward(listOf(HWHeightArgs(enrollment)))
                for (resultBeforeManual in listOf(false, true)) {
                    val result = CompletableDeferred<BlockHeight>()
                    coEvery { SdkSynchronizer.estimateBirthdayHeight(application, any(), VersionInfo.NETWORK) }
                        .coAnswers { result.await() }
                    var wheelReady = true
                    state().confirmSelection { wheelReady }
                    runCurrent()
                    assertTrue(state().primaryButton.isLoading)
                    wheelReady = false
                    if (resultBeforeManual) {
                        result.complete(BlockHeight.new(target))
                        runCurrent()
                        assertNotNull(pending.value[source.id])
                    }

                    assertNotNull(state().secondaryButton).onClick()
                    if (!resultBeforeManual) result.complete(BlockHeight.new(target))
                    runCurrent()
                    assertNull(pending.value[source.id])
                    assertEquals(listOf(manual), routes)
                    routes.clear()
                }
            }
        } finally {
            unmockkObject(SdkSynchronizer.Companion)
        }
    }

    @Test
    fun dateHelpOnlyOpensFromItsOwnEntryEvenIfTheQueuedCallbackRunsLater() = runTest {
        val origin = mockk<NavBackStackEntry> { every { id } returns "restore-picker" }
        val replacement = mockk<NavBackStackEntry> { every { id } returns "next-screen" }
        val scoped = NavigationRouterImpl()
        val observer = scoped.registerEntryObserver()
        observer.update(ActiveNavigationEntry(origin.id, route = null))
        val vm = RestoreDateVM(RestoreDateArgs("session"), scoped, mockk(), errorMapper, origin.id)
        val current = MutableStateFlow(origin)
        val routes = mutableListOf<NavigationCommand>()
        val dispatch = CompletableDeferred<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            scoped.observePipeline().collect { queued ->
                val custom = assertIs<CustomNavigationCommand>(queued)
                dispatch.await()
                val owned = custom.block(current.value) as? NavigationCommand.ForEntry
                if (owned != null) {
                    routes.add(assertNotNull(owned.buildCommand()))
                    owned.acknowledge(true)
                }
            }
        }
        observe(vm, vm.state) {
            val help = assertNotNull(assertNotNull(vm.state.value.content).dialogButton)
            help.onClick()
            runCurrent()
            current.value = replacement
            observer.update(ActiveNavigationEntry(replacement.id, route = null))
            dispatch.complete(Unit)
            runCurrent()
            assertTrue(routes.isEmpty())
            current.value = origin
            observer.update(ActiveNavigationEntry(origin.id, route = null))
            help.onClick()
            runCurrent()
            val expected: NavigationCommand = NavigationCommand.Forward(listOf(SeedInfo))
            assertEquals(listOf(expected), routes)
        }
    }

    @Test
    fun restoreHeightClearsItsSessionOnlyAfterItsOwnBackIsAccepted() = runTest {
        val origin = mockk<NavBackStackEntry> { every { id } returns "restore-height" }
        val replacement = mockk<NavBackStackEntry> { every { id } returns "other-entry" }
        val current = MutableStateFlow(replacement)
        val router = NavigationRouterImpl()
        val observer = router.registerEntryObserver()
        observer.update(ActiveNavigationEntry(replacement.id, route = null))
        val manual = RestoreHeightVM(RestoreHeight("session"), router, origin.id)
        val estimated = RestoreEstimationVM(RestoreEstimationArgs("session", target), router, mockk(), origin.id)
        val routes = mutableListOf<NavigationCommand>()
        var cancellations = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            router.observePipeline().collect { queued ->
                val scoped = (queued as? CustomNavigationCommand)?.block?.invoke(current.value)
                    as? NavigationCommand.ForEntry
                if (scoped != null) {
                    if (scoped.isStillAllowed()) routes.add(assertNotNull(scoped.buildCommand()))
                    scoped.acknowledge(true)
                } else {
                    assertFalse(queued is NavigationCommand)
                }
            }
        }
        try {
            assertNotNull(manual.state.value.secondaryButton).onClick()
            estimated.state.value.primaryButton.onClick()
            manual.close { cancellations++ }
            runCurrent()
            assertTrue(routes.isEmpty())
            assertEquals(0, cancellations)

            current.value = origin
            observer.update(ActiveNavigationEntry(origin.id, route = null))
            assertNotNull(manual.state.value.secondaryButton).onClick()
            estimated.state.value.primaryButton.onClick()
            manual.close { cancellations++ }
            runCurrent()
            val expected = listOf<NavigationCommand>(
                NavigationCommand.Forward(listOf(RestoreDateArgs("session"))),
                NavigationCommand.Forward(listOf(RestoreTorArgs("session", target))),
                NavigationCommand.Back,
            )
            assertEquals(expected, routes)
            assertEquals(1, cancellations)
        } finally {
            manual.viewModelScope.cancel()
            estimated.viewModelScope.cancel()
        }
    }

    @Test
    fun resyncBirthdayStepsNameAndOpenTheSameHelpAction() = runTest {
        val resyncDate = mockk<GetResyncDataFromHeightUseCase> {
            coEvery { this@mockk(any<BlockHeight>()) } returns YearMonth.of(2020, 4)
        }
        val errors = ResyncErrorMapperUseCase(errorMapper)
        val date = ResyncDateVM(ResyncDateArgs("resync", target), router, mockk<Application>(), resyncDate, errors)
        val estimate = ResyncEstimationVM(
            ResyncEstimationArgs("resync", target), router, mockk(), resyncDate, mockk(), errors,
        )
        val height = ResyncHeightVM(router, mockk(), errors)
        val name = stringRes(DesignR.string.accessibility_wallet_birthday_help)
        observe(date, date.state) {
            val button = assertNotNull(date.state.value.content?.dialogButton)
            assertEquals(name, button.contentDescription)
            button.onClick()
        }
        observe(estimate, estimate.state) {
            val button = assertNotNull(estimate.state.value.content).dialogButton
            assertEquals(name, button.contentDescription)
            button.onClick()
        }
        observe(height, height.state) {
            val button = assertNotNull(height.state.value.content?.dialogButton)
            assertEquals(name, button.contentDescription)
            button.onClick()
        }
        verify(exactly = 3) { router.forward(HeightInfoArgs) }
    }

    @Test
    fun sharedEnrollmentRejectsInvalidCurrentInputForEveryEnrollment() = runTest {
        for ((input, expected) in valid) {
            val io = EnrollmentIo(router)
            for (enrollment in io.enrollments) {
                val vm = HWHeightVM(HWHeightArgs(enrollment), io.createAccount, router, errorMapper, viewOnlyContent())
                observe(vm, vm.state) {
                    rejectInvalidDrafts { assertNotNull(vm.state.value.content) }
                    assertNull(vm.state.value.error)
                    io.verifyCalls(enrollment, BlockHeight.new(expected), count = 0)
                    submitHeight(input) { assertNotNull(vm.state.value.content) }
                    io.verifyCalls(enrollment, BlockHeight.new(expected), count = 1)
                }
            }
        }
    }

    private fun TestScope.rejectInvalidDrafts(state: () -> BlockHeightState) {
        for (input in invalid) {
            state().blockHeight.onValueChange(heightText(target.toString()))
            runCurrent()
            val retained = state().primaryButton
            assertTrue(retained.isEnabled)
            state().blockHeight.onValueChange(heightText(input))
            retained.onClick()
            runCurrent()
            assertFalse(state().primaryButton.isEnabled, input)
            retained.onClick()
            state().primaryButton.onClick()
            runCurrent()
        }
    }

    private fun TestScope.submitHeight(input: String, state: () -> BlockHeightState) {
        state().blockHeight.onValueChange(heightText(input))
        runCurrent()
        assertTrue(state().primaryButton.isEnabled, input)
        state().primaryButton.onClick()
        runCurrent()
    }

    private fun TestScope.observe(vm: ViewModel, flow: Flow<*>, checkState: () -> Unit) {
        val subscription = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { flow.collect {} }
        try {
            runCurrent()
            checkState()
        } finally {
            subscription.cancel()
            vm.viewModelScope.cancel()
        }
    }

    private fun heightText(input: String): NumberTextFieldInnerState {
        val normalized = ZashiNumberTextFieldParser.normalizeInput(input)
        return NumberTextFieldInnerState(
            innerTextFieldState = InnerTextFieldState(value = stringRes(normalized)),
            amount = ZashiNumberTextFieldParser.toBigDecimalOrNull(normalized),
        )
    }

    private fun viewOnlyContent(): ViewOnlyContent = mockk {
        every { enrollmentBranding } returns HWWalletBranding(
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
    }

    private class EnrollmentIo(router: NavigationRouter) {
        private val keystoneAccounts = mockk<ZcashAccounts>(relaxed = true) {
            every { accounts } returns listOf(mockk(relaxed = true))
        }
        private val walletEnrollment = EditAccountFixtures.enrollmentAccess()
        private val session = KeystoneEnrollmentSession(walletEnrollment)
        private val account = mockk<Account>()
        private val accounts = mockk<AccountDataSource>(relaxed = true) {
            coEvery { importKeystoneAccount(any(), any(), any(), any(), any()) } returns account
        }
        private val ledger = mockk<LedgerAccountImporter>(relaxed = true) {
            every { hasPendingPairing() } returns true
            every { committedBirthday() } returns null
            every { committedBirthdays } returns flowOf(null)
        }
        private val viewOnly = mockk<ViewOnlyAccountImporter>(relaxed = true) {
            every { hasPendingImport() } returns true
            every { committedBirthday() } returns null
            every { committedBirthdays } returns flowOf(null)
        }

        val enrollments = listOf(
            HWWalletEnrollment.Keystone(EditAccountFixtures.startKeystone(session, keystoneAccounts)),
            HWWalletEnrollment.Ledger,
            HWWalletEnrollment.ViewOnly,
        )
        val createAccount = CreateHWWalletAccountUseCase(
            keystoneSession = session,
            createKeystoneAccount = CreateKeystoneAccountUseCase(accounts, mockk(relaxed = true), walletEnrollment),
            ledgerAccountImporter = ledger,
            viewOnlyAccountImporter = viewOnly,
            navigationRouter = router,
            appAccess = AppAccessSession().apply { unlock() },
        )

        fun verifyCalls(enrollment: HWWalletEnrollment, height: BlockHeight, count: Int) {
            when (enrollment) {
                is HWWalletEnrollment.Keystone -> {
                    coVerify(exactly = count) { accounts.importKeystoneAccount(any(), any(), any(), any(), any()) }
                    coVerify(exactly = count) { accounts.importKeystoneAccount(any(), any(), any(), any(), height) }
                }
                HWWalletEnrollment.Ledger -> {
                    coVerify(exactly = count) { ledger.importAccount(any(), any(), any()) }
                    coVerify(exactly = count) { ledger.importAccount(height, any(), any()) }
                }
                HWWalletEnrollment.ViewOnly -> {
                    verify(exactly = count) { viewOnly.continueWithBirthday(any()) }
                    verify(exactly = count) { viewOnly.continueWithBirthday(height) }
                }
            }
        }
    }
}
