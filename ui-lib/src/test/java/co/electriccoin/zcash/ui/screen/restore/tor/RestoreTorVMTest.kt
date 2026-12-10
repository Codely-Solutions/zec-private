package co.electriccoin.zcash.ui.screen.restore.tor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.bip39.Mnemonics
import cash.z.ecc.android.sdk.SdkSynchronizer
import cash.z.ecc.android.sdk.model.BlockHeight
import cash.z.ecc.android.sdk.model.ZcashNetwork
import cash.z.ecc.sdk.type.fromResources
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.LceError
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.WalletInitializationConflictException
import co.electriccoin.zcash.ui.common.repository.WalletRepository
import co.electriccoin.zcash.ui.common.usecase.ClipboardTextSample
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.RestoreWalletUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateSeedUseCase
import co.electriccoin.zcash.ui.design.component.NumberTextFieldInnerState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByNumber
import co.electriccoin.zcash.ui.screen.restore.date.RestoreDateArgs
import co.electriccoin.zcash.ui.screen.restore.date.RestoreDateVM
import co.electriccoin.zcash.ui.screen.restore.estimation.RestoreEstimationArgs
import co.electriccoin.zcash.ui.screen.restore.estimation.RestoreEstimationVM
import co.electriccoin.zcash.ui.screen.restore.height.RestoreHeight
import co.electriccoin.zcash.ui.screen.restore.height.RestoreHeightVM
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSeedArgs
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSeedVM
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.YearMonth
import java.time.ZoneId
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.toKotlinInstant

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RestoreTorVMTest {
    private val context = RuntimeEnvironment.getApplication()
    private val navigation = mockk<NavigationRouter>(relaxed = true)
    private val repository = mockk<WalletRepository>()
    private val viewModels = mutableListOf<ViewModel>()
    private val birthday = 2_500_123L
    private val words = Mnemonics.MnemonicCode(ByteArray(32)).words.map { it.concatToString() }

    @BeforeTest
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun restoreWithAnExpiredSessionReturnsToSeedWithoutInitializing() = runVmTest {
        val vm = tor(enteredSeed(), RestoreTorArgs(sessionId = "expired-session", blockHeight = birthday))

        assertNotNull(vm.state.value.content).primary.onClick()
        runCurrent()

        verify(exactly = 1) { navigation.backTo(RestoreSeedArgs::class) }
        verify(exactly = 0) { repository.restoreWallet(any(), any(), any(), any(), any()) }
        assertNull(vm.state.first { !it.isLoading }.error)
    }

    @Test
    fun restoreUsesTheCurrentTorChoiceBeforeTheCheckboxRerenders() = runVmTest {
        val seed = enteredSeed()
        val args = enterBirthday(seed)
        val phrase = assertNotNull(seed.restoreSession.resolve(args.sessionId))
        val network = ZcashNetwork.fromResources(context)
        every { repository.restoreWallet(network, phrase, BlockHeight.new(birthday), true, any()) } returns
            CompletableDeferred(Unit)
        val vm = tor(seed, args)
        val rendered = assertNotNull(vm.bindSetupOwner(vm.state.value) { true }.content)
        assertFalse(rendered.checkbox.isChecked)
        rendered.checkbox.onClick()
        rendered.primary.onClick()
        runCurrent()

        verify(exactly = 1) { repository.restoreWallet(network, phrase, BlockHeight.new(birthday), true, any()) }
        verify(exactly = 0) { repository.restoreWallet(any(), any(), any(), false, any()) }
    }

    @Test
    fun restoreKeepsTheSeedAfterConflictAndClearsItOnlyAfterSuccessfulSubmission() = runVmTest {
        val seed = enteredSeed()
        val args = enterBirthday(seed)
        val phrase = assertNotNull(seed.restoreSession.resolve(args.sessionId))
        val firstAttempt = CompletableDeferred<Unit>()
        val retry = CompletableDeferred<Unit>()
        val network = ZcashNetwork.fromResources(context)
        every { repository.restoreWallet(network, phrase, BlockHeight.new(birthday), true, any()) } returnsMany
            listOf(firstAttempt, retry)
        val vm = tor(seed, args)

        val initial = assertNotNull(vm.state.value.content)
        assertFalse(initial.checkbox.isChecked)
        initial.checkbox.onClick()
        val enabled = assertNotNull(vm.state.first { it.content?.checkbox?.isChecked == true }.content)
        assertEquals(stringRes(R.string.torSettingsSheet_title), enabled.checkbox.title)
        assertEquals(stringRes(R.string.root_existingWallet_restore), enabled.primary.text)
        enabled.primary.onClick()

        val loading = assertNotNull(vm.state.first { it.content?.primary?.isLoading == true }.content)
        assertFalse(loading.secondary.isEnabled)
        loading.onBack()
        loading.secondary.onClick()
        loading.checkbox.onClick()
        enabled.primary.onClick()
        runCurrent()

        verify(exactly = 0) { navigation.back() }
        verify(exactly = 1) { repository.restoreWallet(network, phrase, BlockHeight.new(birthday), true, any()) }
        assertTrue(assertNotNull(vm.state.value.content).checkbox.isChecked)
        assertTrue(seed.restoreSession.resolve(args.sessionId) === phrase)

        firstAttempt.completeExceptionally(WalletInitializationConflictException())
        val failed = vm.state.first { it.error != null && it.content?.primary?.isLoading == false }
        val errorSheet = assertIs<LceError.BottomSheet>(failed.error).state
        assertEquals(stringRes(R.string.wallet_initialization_conflict), errorSheet.message)
        assertEquals(stringRes(R.string.general_close), errorSheet.primaryAction.text)
        assertTrue(seed.restoreSession.resolve(args.sessionId) === phrase)
        val retained = assertNotNull(seed.state.first { it?.nextButton != null })
        assertTrue(retained.seed.values.all { it.innerState.value.isNotBlank() })

        val close = assertIs<LceError.BottomSheet>(vm.bindSetupOwner(failed) { true }.error).state.primaryAction
        close.onClick()
        val corrected = vm.state.first { it.error == null && !it.isLoading }
        verify(exactly = 1) { repository.restoreWallet(network, phrase, BlockHeight.new(birthday), true, any()) }
        assertNotNull(vm.bindSetupOwner(corrected) { true }.content).primary.onClick()
        vm.state.first { it.error == null && it.content?.primary?.isLoading == true }
        assertTrue(seed.restoreSession.resolve(args.sessionId) === phrase)
        retry.complete(Unit)

        vm.state.first { !it.isLoading && it.error == null && it.content?.primary?.isLoading == false }
        assertNull(seed.restoreSession.resolve(args.sessionId))
        val cleared = assertNotNull(seed.state.first { state ->
            state != null && state.seed.values.all { it.innerState.value.isEmpty() }
        })
        assertNull(cleared.nextButton)
        verify(exactly = 2) { repository.restoreWallet(network, phrase, BlockHeight.new(birthday), true, any()) }
    }

    @Test
    fun restoreCannotStartWhileTheSameRouteIsWaitingForBackAcknowledgement() = runVmTest {
        val seed = enteredSeed()
        val args = enterBirthday(seed)
        val entry = mockk<NavBackStackEntry> { every { id } returns "restore-tor-entry" }
        val origin = ActiveNavigationEntry(entry.id, null, foregroundActivation = 1)
        val active = MutableStateFlow<ActiveNavigationEntry?>(origin)
        every { navigation.activeEntry } returns active
        lateinit var back: NavigationCommand.ForEntry
        every { navigation.custom(any()) } answers {
            val build = firstArg<(NavBackStackEntry?) -> NavigationCommand?>()
            back = assertIs<NavigationCommand.ForEntry>(build(entry))
        }
        every { repository.restoreWallet(any(), any(), any(), any(), any()) } returns CompletableDeferred(Unit)
        val vm = tor(seed, args, sourceEntryId = "restore-tor-entry")
        val controls = assertNotNull(vm.bindSetupOwner(vm.state.value) { true }.content)

        controls.secondary.onClick()
        controls.primary.onClick()
        controls.onBack()
        runCurrent()
        assertSame(NavigationCommand.Back, back.buildCommand())
        verify(exactly = 1) { navigation.custom(any()) }
        verify(exactly = 0) { repository.restoreWallet(any(), any(), any(), any(), any()) }

        assertEquals(0L, vm.reopenRequests.value)
        active.value = origin.copy(foregroundActivation = 2)
        assertFalse(back.isStillAllowed())
        back.acknowledge(false)
        runCurrent()
        assertEquals(1L, vm.reopenRequests.value)
        controls.primary.onClick()
        runCurrent()
        verify(exactly = 1) { repository.restoreWallet(any(), any(), any(), any(), any()) }
    }

    @Test
    fun onlyAcknowledgedBackAbandonsTheOriginalFailedIntentAfterAConflict() = runVmTest {
        val seed = enteredSeed()
        val args = enterBirthday(seed)
        val phrase = assertNotNull(seed.restoreSession.resolve(args.sessionId))
        val network = ZcashNetwork.fromResources(context)
        val height = BlockHeight.new(birthday)
        val entry = mockk<NavBackStackEntry> { every { id } returns "restore-tor-entry" }
        val origin = ActiveNavigationEntry(entry.id, null, foregroundActivation = 1)
        every { navigation.activeEntry } returns MutableStateFlow<ActiveNavigationEntry?>(origin)
        lateinit var back: NavigationCommand.ForEntry
        every { navigation.custom(any()) } answers {
            back = assertIs<NavigationCommand.ForEntry>(firstArg<(NavBackStackEntry?) -> NavigationCommand?>()(entry))
        }
        every { repository.restoreWallet(network, phrase, height, false, any()) } returns
            CompletableDeferred<Unit>().apply { completeExceptionally(IllegalStateException("Synthetic failure")) }
        every { repository.restoreWallet(network, phrase, height, true, any()) } returns
            CompletableDeferred<Unit>().apply { completeExceptionally(WalletInitializationConflictException()) }
        every { repository.abandonUnwrittenRestore(any(), any(), any(), any()) } returns Unit
        val vm = tor(seed, args, sourceEntryId = entry.id)
        assertNotNull(vm.bindSetupOwner(vm.state.value) { true }.content).primary.onClick()
        val failed = vm.state.first { it.error != null }
        assertIs<LceError.BottomSheet>(vm.bindSetupOwner(failed) { true }.error).state.onBack()
        val cleared = vm.state.first { it.error == null && !it.isLoading }
        val form = assertNotNull(vm.bindSetupOwner(cleared) { true }.content)
        form.checkbox.onClick()
        form.primary.onClick()
        val conflict = vm.state.first { it.error != null }
        val close = assertIs<LceError.BottomSheet>(vm.bindSetupOwner(conflict) { true }.error).state.primaryAction
        assertEquals(stringRes(R.string.general_close), close.text)
        close.onClick()
        val reopened = vm.state.first { it.error == null && !it.isLoading }
        val cancel = assertNotNull(vm.bindSetupOwner(reopened) { true }.content).secondary.onClick

        cancel()
        runCurrent()
        back.acknowledge(false)
        runCurrent()
        verify(exactly = 0) { repository.abandonUnwrittenRestore(any(), any(), any(), any()) }

        cancel()
        runCurrent()
        back.acknowledge(true)
        runCurrent()
        verify(exactly = 1) { repository.abandonUnwrittenRestore(network, phrase, height, false) }
        assertSame(phrase, seed.restoreSession.resolve(args.sessionId))
    }

    @Test
    fun changedTorChoiceCannotRepeatARejectedRestoreFromTheErrorSheet() = runVmTest {
        val seed = enteredSeed()
        val args = enterBirthday(seed)
        val phrase = assertNotNull(seed.restoreSession.resolve(args.sessionId))
        val network = ZcashNetwork.fromResources(context)
        val height = BlockHeight.new(birthday)
        val incomplete = CompletableDeferred<Unit>()
        val rejected = CompletableDeferred<Unit>()
        every { repository.restoreWallet(network, phrase, height, true, any()) } returnsMany
            listOf(incomplete, CompletableDeferred(Unit))
        every { repository.restoreWallet(network, phrase, height, false, any()) } returns rejected
        val vm = tor(seed, args)
        val initial = assertNotNull(vm.bindSetupOwner(vm.state.value) { true }.content)
        initial.checkbox.onClick()
        initial.primary.onClick()
        runCurrent()
        incomplete.completeExceptionally(IllegalStateException("Incomplete setup"))
        val firstFailure = vm.state.first { it.error != null }
        val oldRetry = assertIs<LceError.BottomSheet>(vm.bindSetupOwner(firstFailure) { true }.error).state
        oldRetry.onBack()
        val cleared = vm.state.first { it.error == null && !it.isLoading }
        val form = assertNotNull(vm.bindSetupOwner(cleared) { true }.content)
        form.checkbox.onClick()
        form.primary.onClick()
        runCurrent()
        rejected.completeExceptionally(WalletInitializationConflictException())
        val conflict = vm.state.first { it.error != null }
        val close = assertIs<LceError.BottomSheet>(vm.bindSetupOwner(conflict) { true }.error).state.primaryAction
        assertEquals(stringRes(R.string.general_close), close.text)

        oldRetry.primaryAction.onClick()
        close.onClick()
        runCurrent()
        verify(exactly = 1) { repository.restoreWallet(network, phrase, height, false, any()) }
        verify(exactly = 1) { repository.restoreWallet(network, phrase, height, true, any()) }
        assertSame(phrase, seed.restoreSession.resolve(args.sessionId))
        val correction = assertNotNull(vm.bindSetupOwner(vm.state.value) { true }.content)
        assertFalse(correction.checkbox.isChecked)
        correction.checkbox.onClick()
        correction.primary.onClick()
        runCurrent()
        verify(exactly = 2) { repository.restoreWallet(network, phrase, height, true, any()) }
        assertNull(seed.restoreSession.resolve(args.sessionId))
    }

    @Test
    fun restoreRetryUsesTheGrantThatDisplayedIt() = runVmTest {
        val seed = enteredSeed()
        val args = enterBirthday(seed)
        val failedRestore = CompletableDeferred<Unit>()
        every { repository.restoreWallet(any(), any(), any(), any(), any()) } returnsMany
            listOf(failedRestore, CompletableDeferred(Unit))
        val vm = tor(seed, args)
        val access = AppAccessSession()
        access.unlock()
        val original = assertNotNull(access.grant.value)
        val displayed = vm.bindSetupOwner(vm.state.value) { access.permits(original) }
        assertNotNull(displayed.content).primary.onClick()
        runCurrent()
        failedRestore.completeExceptionally(IllegalStateException("Incomplete setup"))
        val failure = vm.state.first { it.error != null }
        val previousRetry = assertIs<LceError.BottomSheet>(
            vm.bindSetupOwner(failure) { access.permits(original) }.error
        ).state.primaryAction

        access.lock()
        access.unlock()
        val current = assertNotNull(access.grant.value)
        previousRetry.onClick()
        runCurrent()
        verify(exactly = 1) { repository.restoreWallet(any(), any(), any(), any(), any()) }
        assertNotNull(seed.restoreSession.resolve(args.sessionId))

        val currentRetry = assertIs<LceError.BottomSheet>(
            vm.bindSetupOwner(failure) { access.permits(current) }.error
        ).state.primaryAction
        currentRetry.onClick()
        runCurrent()
        verify(exactly = 2) { repository.restoreWallet(any(), any(), any(), any(), any()) }
        assertNull(seed.restoreSession.resolve(args.sessionId))
    }

    @Test
    fun resetWithdrawsAnOpenRestoreEntryAndItsSeed() = runVmTest {
        val writeAccess = WalletWriteAccess()
        val seed = enteredSeed(writeAccess)
        val args = enterBirthday(seed)
        val vm = tor(seed, args)
        assertNotNull(seed.restoreSession.resolve(args.sessionId))

        writeAccess.beginReset()
        writeAccess.finishReset()
        assertNull(seed.restoreSession.resolve(args.sessionId))
        runCurrent()
        val cleared = assertNotNull(seed.state.first { current ->
            current != null && current.seed.values.all { it.innerState.value.isEmpty() }
        })
        assertNull(cleared.nextButton)
        assertNotNull(vm.state.value.content).primary.onClick()
        runCurrent()
        verify(exactly = 0) { repository.restoreWallet(any(), any(), any(), any(), any()) }
    }

    @Test
    fun restoreFromMonthRetriesEstimationAndUsesTheDisplayedHeightAndTorChoice() = runVmTest {
        val forwarded = recordForwardedRoutes()
        val seed = enteredSeed()
        assertNotNull(seed.state.first { it != null }?.pasteButton).onClick()
        assertNotNull(seed.state.first { it?.nextButton != null }?.nextButton).onClick()
        runCurrent()
        val seedRoute = assertIs<RestoreHeight>(forwarded.single())
        val phrase = assertNotNull(seed.restoreSession.resolve(seedRoute.sessionId))
        val height = RestoreHeightVM(seedRoute, navigation).also { viewModels += it }
        assertNotNull(height.state.value.secondaryButton).onClick()
        runCurrent()
        val dateRoute = assertIs<RestoreDateArgs>(forwarded.last())
        assertEquals(seedRoute.sessionId, dateRoute.sessionId)

        val month = YearMonth.of(2024, 8)
        val expectedDate = month.atDay(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toKotlinInstant()
        val estimatedHeight = BlockHeight.new(birthday)
        val retry = CompletableDeferred<BlockHeight>()
        mockkObject(SdkSynchronizer.Companion)
        try {
            coEvery {
                SdkSynchronizer.estimateBirthdayHeight(context, expectedDate, VersionInfo.NETWORK)
            } throws IllegalStateException("Synthetic estimation failure") coAndThen { retry.await() }
            val errors = ErrorMapperUseCase(mockk(), mockk(), mockk(relaxed = true))
            val date = RestoreDateVM(dateRoute, navigation, context, errors)
                .also { viewModels += it }
            assertNotNull(date.state.value.content).onYearMonthChange(month)
            val picked = assertNotNull(date.state.first { it.content?.selection == month }.content)
            picked.confirmSelection { true }

            val failed = date.state.first { it.error != null }
            assertEquals(month, failed.content?.selection)
            assertEquals(listOf(seedRoute, dateRoute), forwarded)
            assertSame(phrase, seed.restoreSession.resolve(seedRoute.sessionId))
            assertIs<LceError.BottomSheet>(failed.error).state.primaryAction.onClick()
            date.state.first { it.error == null && it.content?.primaryButton?.isLoading == true }
            assertEquals(listOf(seedRoute, dateRoute), forwarded)
            retry.complete(estimatedHeight)
            runCurrent()

            val estimateRoute = assertIs<RestoreEstimationArgs>(forwarded.last())
            assertEquals(seedRoute.sessionId, estimateRoute.sessionId)
            val estimate = RestoreEstimationVM(estimateRoute, navigation, mockk()).also { viewModels += it }
            assertEquals(stringResByNumber(birthday, 0), estimate.state.value.blockHeightText)
            estimate.state.value.primaryButton.onClick()
            runCurrent()
            val torRoute = assertIs<RestoreTorArgs>(forwarded.last())
            assertEquals(RestoreTorArgs(seedRoute.sessionId, birthday), torRoute)

            val network = ZcashNetwork.fromResources(context)
            val completedRestore = CompletableDeferred(Unit)
            every { repository.restoreWallet(network, phrase, estimatedHeight, true, any()) } returns completedRestore
            val tor = tor(seed, torRoute)
            val unchecked = assertNotNull(tor.state.value.content)
            assertFalse(unchecked.checkbox.isChecked)
            unchecked.checkbox.onClick()
            val checked = assertNotNull(tor.state.first { it.content?.checkbox?.isChecked == true }.content)
            checked.primary.onClick()
            runCurrent()

            verify(exactly = 1) { repository.restoreWallet(network, phrase, estimatedHeight, true, any()) }
            assertNull(seed.restoreSession.resolve(seedRoute.sessionId))
            coVerify(exactly = 2) {
                SdkSynchronizer.estimateBirthdayHeight(context, expectedDate, VersionInfo.NETWORK)
            }
        } finally {
            retry.cancel()
            unmockkObject(SdkSynchronizer.Companion)
        }
    }

    @Test
    fun leavingMonthPickerCancelsTheInFlightEstimate() = runVmTest {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        mockkObject(SdkSynchronizer.Companion)
        try {
            coEvery { SdkSynchronizer.estimateBirthdayHeight(context, any(), VersionInfo.NETWORK) } coAnswers {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
            val date = RestoreDateVM(
                RestoreDateArgs("opaque-test-session"),
                navigation,
                context,
                ErrorMapperUseCase(mockk(), mockk(), mockk(relaxed = true)),
            ).also { viewModels += it }
            val state = assertNotNull(date.state.value.content)
            state.confirmSelection { true }
            started.await()

            state.onBack()
            runCurrent()

            assertTrue(cancelled.isCompleted)
            verify(exactly = 1) { navigation.back() }
            verify(exactly = 0) { navigation.forward(*anyVararg()) }
        } finally {
            unmockkObject(SdkSynchronizer.Companion)
        }
    }

    private fun enteredSeed(writeAccess: WalletWriteAccess = WalletWriteAccess()) = RestoreSeedVM(
        navigationRouter = navigation,
        validateSeed = ValidateSeedUseCase(),
        readClipboardText = mockk {
            every { this@mockk() } returns ClipboardTextSample(words.joinToString(" "), ownership = null)
        },
        clearClipboard = mockk(relaxed = true),
        walletWriteAccess = writeAccess,
    ).also { viewModels += it }

    private suspend fun TestScope.enterBirthday(seed: RestoreSeedVM): RestoreTorArgs {
        val forwarded = recordForwardedRoutes()
        assertNotNull(seed.state.first { it != null }?.pasteButton).onClick()
        assertNotNull(seed.state.first { it?.nextButton != null }?.nextButton).onClick()
        runCurrent()
        val seedRoute = assertIs<RestoreHeight>(forwarded.single())
        val height = RestoreHeightVM(seedRoute, navigation).also { viewModels += it }
        height.state.value.blockHeight.onValueChange(NumberTextFieldInnerState.fromAmount(birthday.toBigDecimal()))
        height.state.first { it.primaryButton.isEnabled }.primaryButton.onClick()
        runCurrent()
        assertEquals(2, forwarded.size)
        val torRoute = assertIs<RestoreTorArgs>(forwarded.last())
        assertEquals(seedRoute.sessionId, torRoute.sessionId)
        assertEquals(birthday, torRoute.blockHeight)
        return torRoute
    }

    private fun recordForwardedRoutes() = mutableListOf<Any>().also { forwarded ->
        every { navigation.forward(*anyVararg()) } answers {
            (args[0] as Array<*>).filterNotNull().forEach { forwarded.add(it) }
        }
    }

    private fun tor(seed: RestoreSeedVM, args: RestoreTorArgs, sourceEntryId: String? = null) = RestoreTorVM(
        args = args,
        seedEntry = seed,
        navigationRouter = navigation,
        restoreWallet = RestoreWalletUseCase(repository, context),
        errorStateMapper = ErrorMapperUseCase(mockk(), mockk(), mockk(relaxed = true)),
        sourceEntryId = sourceEntryId,
    ).also { viewModels += it }

    private fun runVmTest(block: suspend TestScope.() -> Unit) = runTest {
        try {
            block()
        } finally {
            val jobs = viewModels.mapNotNull { it.viewModelScope.coroutineContext[Job] }
            jobs.forEach { it.cancel() }
            jobs.joinAll()
        }
    }
}
