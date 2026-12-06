package co.electriccoin.zcash.ui.screen.exportvk.detail

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.BaseNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.VKType
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException
import co.electriccoin.zcash.ui.common.repository.BiometricsFailureException
import co.electriccoin.zcash.ui.common.usecase.DeleteSharedQRImagesUseCase
import co.electriccoin.zcash.ui.common.usecase.GetVKUseCase
import co.electriccoin.zcash.ui.common.usecase.ShareQRUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.Deregisterable
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.registerInstanceFactory
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The viewing key export screen (MOB-1883): the content starts hidden behind a placeholder of a fixed length
 * and only reveals once biometrics pass, Hide never prompts but a second Reveal does, the QR tab opens first,
 * Share only works once revealed and always sends the key string together with its QR PNG whichever tab is
 * open, the copy follows the exported key type, and leaving the screen deletes the shared QR PNG.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VKDetailVMTest {
    private lateinit var dispatcher: TestDispatcher
    private lateinit var permissionFactory: Deregisterable

    @BeforeTest
    fun setUp() {
        // Supply a real callback for MockK's permission matcher on JDKs that cannot instantiate Function0.
        permissionFactory = registerInstanceFactory<() -> Boolean> { { false } }
        dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        permissionFactory.deregister()
    }

    @Test
    fun hiddenContentNeverCarriesTheRealKey() =
        runTest(dispatcher) {
            val vm = startedVm()

            val qrContent = assertIs<VKContentState.Qr>(requireNotNull(vm.state.value).content)
            assertFalse(qrContent.isRevealed)
            assertFalse(qrContent.data.contains(KEY))
            assertEquals(stringRes(R.string.exportViewingKey_reveal), qrContent.hiddenLabel)
            assertFalse(requireNotNull(vm.state.value).secondaryButton.isEnabled)

            switchToKeyTab(vm)

            val keyContent = assertIs<VKContentState.Key>(requireNotNull(vm.state.value).content)
            assertFalse(keyContent.isRevealed)
            assertFalse(keyContent.data.contains(KEY))
            assertEquals(stringRes(R.string.exportViewingKey_reveal), keyContent.hiddenLabel)
        }

    @Test
    fun revealPromptsBiometricsOnceAndShowsTheKey() =
        runTest(dispatcher) {
            val biometrics = biometrics(succeeds = true)
            val vm = startedVm(biometricRepository = biometrics)

            reveal(vm)

            val state = requireNotNull(vm.state.value)
            coVerify(exactly = 1) { biometrics.requestBiometrics(any()) }
            val content = assertIs<VKContentState.Qr>(state.content)
            assertTrue(content.isRevealed)
            assertEquals(KEY, content.data)
            assertTrue(state.secondaryButton.isEnabled)
            assertEquals(stringRes(R.string.exportViewingKey_hide), state.primaryButton.text)
            assertEquals(R.drawable.ic_seed_hide, state.primaryButton.icon)
        }

    @Test
    fun biometricFailureKeepsTheKeyHidden() =
        runTest(dispatcher) {
            val vm = startedVm(biometricRepository = biometrics(succeeds = false))

            reveal(vm)

            assertFalse(assertIs<VKContentState.Qr>(requireNotNull(vm.state.value).content).isRevealed)
            assertFalse(requireNotNull(vm.state.value).secondaryButton.isEnabled)
        }

    @Test
    fun biometricCancellationKeepsTheKeyHidden() =
        runTest(dispatcher) {
            val biometrics =
                mockk<BiometricRepository> {
                    coEvery { requestBiometrics(any()) } throws BiometricsCancelledException()
                }
            val vm = startedVm(biometricRepository = biometrics)

            reveal(vm)

            assertFalse(assertIs<VKContentState.Qr>(requireNotNull(vm.state.value).content).isRevealed)
        }

    @Test
    fun hideDoesNotPromptAgain() =
        runTest(dispatcher) {
            val biometrics = biometrics(succeeds = true)
            val vm = startedVm(biometricRepository = biometrics)
            reveal(vm)

            requireNotNull(vm.state.value).primaryButton.onClick()
            advanceUntilIdle()

            coVerify(exactly = 1) { biometrics.requestBiometrics(any()) }
            val state = requireNotNull(vm.state.value)
            assertFalse(assertIs<VKContentState.Qr>(state.content).isRevealed)
            assertEquals(stringRes(R.string.exportViewingKey_reveal), state.primaryButton.text)
            assertEquals(R.drawable.ic_seed_show, state.primaryButton.icon)
        }

    @Test
    fun revealAfterHidePromptsBiometricsAgain() =
        runTest(dispatcher) {
            val biometrics = biometrics(succeeds = true)
            val vm = startedVm(biometricRepository = biometrics)
            reveal(vm)
            requireNotNull(vm.state.value).primaryButton.onClick()
            advanceUntilIdle()

            reveal(vm)

            coVerify(exactly = 2) { biometrics.requestBiometrics(any()) }
            val content = assertIs<VKContentState.Qr>(requireNotNull(vm.state.value).content)
            assertTrue(content.isRevealed)
            assertEquals(KEY, content.data)
        }

    @Test
    fun tabsAreQrThenKeyWithQrSelectedFirst() =
        runTest(dispatcher) {
            val vm = startedVm()

            val state = requireNotNull(vm.state.value)
            assertEquals(
                listOf(
                    stringRes(R.string.exportViewingKey_tab_qr),
                    stringRes(R.string.exportViewingKey_tab_key)
                ),
                state.tabs.map { it.text }
            )
            assertEquals(listOf(true, false), state.tabs.map { it.isSelected })
        }

    @Test
    fun hiddenPlaceholderLengthDoesNotDependOnTheKey() =
        runTest(dispatcher) {
            val short = startedVm(key = KEY)
            val long = startedVm(key = KEY + "x".repeat(LONGER_KEY_PADDING))

            val shortHidden = assertIs<VKContentState.Qr>(requireNotNull(short.state.value).content).data
            val longHidden = assertIs<VKContentState.Qr>(requireNotNull(long.state.value).content).data
            assertEquals(shortHidden.length, longHidden.length)
            assertEquals(shortHidden, longHidden)
            assertTrue(shortHidden.all { it == '*' })
        }

    @Test
    fun tabSwitchKeepsTheRevealStateAndSwapsTheDisclaimer() =
        runTest(dispatcher) {
            val vm = startedVm(type = VKType.FULL, biometricRepository = biometrics(succeeds = true))
            assertEquals(
                stringRes(R.string.exportViewingKey_disclaimer_qr_full),
                requireNotNull(vm.state.value).disclaimer
            )
            reveal(vm)

            switchToKeyTab(vm)

            val state = requireNotNull(vm.state.value)
            assertEquals(1, state.tabs.indexOfFirst { it.isSelected })
            val content = assertIs<VKContentState.Key>(state.content)
            assertTrue(content.isRevealed)
            assertEquals(KEY, content.data)
            assertEquals(stringRes(R.string.exportViewingKey_disclaimer_key_full), state.disclaimer)
        }

    @Test
    fun shareIsIgnoredWhileHidden() =
        runTest(dispatcher) {
            val shareQR = mockk<ShareQRUseCase>(relaxed = true)
            val vm = startedVm(shareQR = shareQR)

            requireNotNull(vm.state.value).secondaryButton.onClick()
            advanceUntilIdle()

            coVerify(exactly = 0) { shareQR(any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun shareSendsTheKeyStringWithItsQrPng() =
        runTest(dispatcher) {
            val shareQR = mockk<ShareQRUseCase>(relaxed = true)
            val vm = startedVm(shareQR = shareQR, biometricRepository = biometrics(true))
            reveal(vm)

            requireNotNull(vm.state.value).secondaryButton.onClick()
            advanceUntilIdle()

            coVerify(exactly = 1) {
                shareQR(
                    qrData = KEY,
                    shareText = stringRes(KEY),
                    sharePickerText = stringRes(R.string.exportViewingKey_share_picker_title),
                    filenamePrefix = match { it.startsWith("zodl_viewing_key_qr_") },
                    centerIcon = null,
                    isAllowed = any()
                )
            }
        }

    @Test
    fun shareOnTheKeyTabSendsTheSamePayload() =
        runTest(dispatcher) {
            val shareQR = mockk<ShareQRUseCase>(relaxed = true)
            val vm = startedVm(shareQR = shareQR, biometricRepository = biometrics(true))
            reveal(vm)
            switchToKeyTab(vm)

            requireNotNull(vm.state.value).secondaryButton.onClick()
            advanceUntilIdle()

            coVerify(exactly = 1) {
                shareQR(
                    qrData = KEY,
                    shareText = stringRes(KEY),
                    sharePickerText = stringRes(R.string.exportViewingKey_share_picker_title),
                    filenamePrefix = match { it.startsWith("zodl_viewing_key_qr_") },
                    centerIcon = null,
                    isAllowed = any()
                )
            }
        }

    @Test
    fun sharingLeavesTheQrPngForTheReceivingApp() =
        runTest(dispatcher) {
            val deleteSharedQRImages = mockk<DeleteSharedQRImagesUseCase>(relaxed = true)
            val vm = startedVm(biometricRepository = biometrics(true), deleteSharedQRImages = deleteSharedQRImages)
            reveal(vm)

            requireNotNull(vm.state.value).secondaryButton.onClick()
            advanceUntilIdle()

            verify(exactly = 0) { deleteSharedQRImages(any()) }
        }

    @Test
    fun relockHidesKeyAndRejectsStaleShareEvenAfterUnlock() =
        runTest(dispatcher) {
            val session = AppAccessSession().apply { unlock() }
            val shareQR = mockk<ShareQRUseCase>(relaxed = true)
            val vm = startedVm(shareQR = shareQR, appAccessSession = session)
            reveal(vm)
            val staleShare = requireNotNull(vm.state.value).secondaryButton.onClick

            session.lock()
            staleShare()
            advanceUntilIdle()
            assertFalse(requireNotNull(vm.state.value).content.isRevealed)

            session.unlock()
            staleShare()
            advanceUntilIdle()
            assertFalse(requireNotNull(vm.state.value).content.isRevealed)
            coVerify(exactly = 0) { shareQR(any(), any(), any(), any(), any(), any()) }
            reveal(vm)
            assertTrue(requireNotNull(vm.state.value).content.isRevealed)
            staleShare()
            advanceUntilIdle()
            coVerify(exactly = 0) { shareQR(any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun biometricResultFromRevokedSessionCannotRevealInTheNextSession() =
        runTest(dispatcher) {
            val session = AppAccessSession().apply { unlock() }
            val result = CompletableDeferred<Unit>()
            val biometrics = mockk<BiometricRepository> {
                coEvery { requestBiometrics(any()) } coAnswers { result.await() }
            }
            val vm = startedVm(biometricRepository = biometrics, appAccessSession = session)
            requireNotNull(vm.state.value).primaryButton.onClick()
            runCurrent()

            session.lock()
            session.unlock()
            result.complete(Unit)
            advanceUntilIdle()

            assertFalse(requireNotNull(vm.state.value).content.isRevealed)
        }

    @Test
    fun lateBiometricApprovalCannotRevealAReviewedKeyAfterAccountChange() = runTest(dispatcher) {
        val ownerStillCurrent = MutableStateFlow(true)
        val result = CompletableDeferred<Unit>()
        val biometrics = mockk<BiometricRepository> {
            coEvery { requestBiometrics(any()) } coAnswers { result.await() }
        }
        val vm = startedVm(biometricRepository = biometrics, ownerStillCurrent = ownerStillCurrent)
        requireNotNull(vm.state.value).primaryButton.onClick()
        runCurrent()

        ownerStillCurrent.value = false
        result.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.isRevealed)
        assertNull(vm.state.value)
    }

    @Test
    fun credentialApprovalWaitsForTheOriginalHostAndDropsAReplacedVisit() = runTest(dispatcher) {
        for (replaced in listOf(false, true)) {
            val first = ActiveNavigationEntry("key", null, routeActivation = 1, foregroundActivation = 1)
            val router = FakeNavigationRouter().apply { activeEntry.value = first }
            val result = CompletableDeferred<Unit>()
            val biometrics = mockk<BiometricRepository> {
                coEvery { requestBiometrics(any()) } coAnswers { result.await() }
            }
            val vm = startedVm(biometricRepository = biometrics, router = router, sourceEntryId = "key")
            val action = requireNotNull(vm.state.value).primaryButton.onClick
            action()
            action()
            runCurrent()
            coVerify(exactly = 1) { biometrics.requestBiometrics(any()) }

            router.activeEntry.value = first.copy(hostResumed = false, foregroundActivation = 2)
            result.complete(Unit)
            runCurrent()
            assertFalse(vm.isRevealed)

            router.activeEntry.value = first.copy(
                routeActivation = if (replaced) 2 else 1,
                foregroundActivation = 3,
            )
            runCurrent()
            assertEquals(!replaced, vm.isRevealed)
            action()
            runCurrent()
            coVerify(exactly = 1) { biometrics.requestBiometrics(any()) }
        }
    }

    @Test
    fun accountChangeBeforeChooserLaunchRevokesTheStagedKeyHandoff() = runTest(dispatcher) {
        val ownerStillCurrent = MutableStateFlow(true)
        val handoff = slot<() -> Boolean>()
        val share = mockk<ShareQRUseCase> {
            coEvery { this@mockk.invoke(any(), any(), any(), any(), any(), capture(handoff)) } returns true
        }
        val vm = startedVm(shareQR = share, ownerStillCurrent = ownerStillCurrent)
        reveal(vm)
        requireNotNull(vm.state.value).secondaryButton.onClick()
        runCurrent()
        val isAllowed = handoff.captured
        assertTrue(isAllowed())
        ownerStillCurrent.value = false
        assertFalse(isAllowed())
        advanceUntilIdle()
        assertNull(vm.state.value)
    }

    @Test
    fun returningToTheSameEntryCannotReviveTheStagedKeyHandoff() = runTest(dispatcher) {
        val handoff = slot<() -> Boolean>()
        val share = mockk<ShareQRUseCase> {
            coEvery { this@mockk.invoke(any(), any(), any(), any(), any(), capture(handoff)) } returns true
        }
        val router = FakeNavigationRouter().apply { activeEntry.value = ActiveNavigationEntry("key", null) }
        val firstVisit = checkNotNull(router.activeEntry.value)
        val vm = startedVm(shareQR = share, router = router, sourceEntryId = "key")
        reveal(vm)
        requireNotNull(vm.state.value).secondaryButton.onClick()
        runCurrent()
        assertTrue(handoff.captured())
        val original = handoff.captured
        router.activeEntry.value = firstVisit.copy(hostResumed = false, foregroundActivation = 1)
        assertFalse(original())
        router.activeEntry.value = firstVisit.copy(foregroundActivation = 2)
        assertFalse(original())

        runCurrent()
        requireNotNull(vm.state.value).secondaryButton.onClick()
        runCurrent()
        assertTrue(handoff.captured())
        assertFalse(original())
    }

    @Test
    fun queuedBackRevokesTheViewingKeyShareBeforeTheEntryIsPopped() = runTest(dispatcher) {
        val handoff = slot<() -> Boolean>()
        val share = mockk<ShareQRUseCase> {
            coEvery { this@mockk.invoke(any(), any(), any(), any(), any(), capture(handoff)) } returns true
        }
        val router = FakeNavigationRouter().apply { activeEntry.value = ActiveNavigationEntry("key", null) }
        val vm = startedVm(shareQR = share, router = router, sourceEntryId = "key")
        reveal(vm)
        val displayed = requireNotNull(vm.state.value)
        displayed.secondaryButton.onClick()
        runCurrent()
        assertTrue(handoff.captured())

        displayed.onBack()
        assertEquals("key", router.activeEntry.value?.id)
        assertEquals(listOf("key"), router.guardedBackEntries)
        assertFalse(handoff.captured())
        displayed.secondaryButton.onClick()
        displayed.primaryButton.onClick()
        runCurrent()
        assertFalse(vm.isRevealed)
        coVerify(exactly = 1) { share(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun hidingAndRevealingAgainCannotReviveAKeyShareTap() = runTest(dispatcher) {
        val handoff = slot<() -> Boolean>()
        val share = mockk<ShareQRUseCase> {
            coEvery { this@mockk.invoke(any(), any(), any(), any(), any(), capture(handoff)) } returns true
        }
        val vm = startedVm(shareQR = share)
        reveal(vm)
        val originalShare = requireNotNull(vm.state.value).secondaryButton
        originalShare.onClick()
        runCurrent()
        val original = handoff.captured
        assertTrue(original())

        reveal(vm) // Hide.
        assertFalse(original())
        reveal(vm)
        assertFalse(original())
        originalShare.onClick()
        runCurrent()
        coVerify(exactly = 1) { share(any(), any(), any(), any(), any(), any()) }

        requireNotNull(vm.state.value).secondaryButton.onClick()
        runCurrent()
        assertTrue(handoff.captured())
        assertFalse(original())
    }

    @Test
    fun leavingTheScreenDeletesTheViewingKeyQrPng() =
        runTest(dispatcher) {
            val deleteSharedQRImages = mockk<DeleteSharedQRImagesUseCase>(relaxed = true)
            val share = mockk<ShareQRUseCase>(relaxed = true)
            val vm = startedVm(shareQR = share, deleteSharedQRImages = deleteSharedQRImages)
            val store = ViewModelStore()
            ViewModelProvider.create(store, viewModelFactory { initializer { vm } })[VKDetailVM::class]
            reveal(vm)
            requireNotNull(vm.state.value).secondaryButton.onClick()
            advanceUntilIdle()
            val prefix = io.mockk.slot<String>()
            coVerify(exactly = 1) { share(any(), any(), any(), capture(prefix), any(), any()) }

            store.clear()

            verify(exactly = 1) { deleteSharedQRImages(prefix.captured) }
        }

    @Test
    fun copyFollowsTheExportedKeyType() =
        runTest(dispatcher) {
            val incoming = requireNotNull(startedVm(type = VKType.INCOMING).state.value)
            assertEquals(stringRes(R.string.exportViewingKey_detail_title_incoming), incoming.title)
            assertEquals(stringRes(R.string.exportViewingKey_detail_subtitle_incoming), incoming.subtitle)
            assertEquals(stringRes(R.string.exportViewingKey_disclaimer_qr_incoming), incoming.disclaimer)

            val full = requireNotNull(startedVm(type = VKType.FULL).state.value)
            assertEquals(stringRes(R.string.exportViewingKey_detail_title_full), full.title)
            assertEquals(stringRes(R.string.exportViewingKey_detail_subtitle_full), full.subtitle)
            assertEquals(stringRes(R.string.exportViewingKey_disclaimer_qr_full), full.disclaimer)
        }

    @Test
    fun missingKeyOffersExplicitBackWithoutAKeyState() =
        runTest(dispatcher) {
            val detailId = "restored-key-detail"
            val router = FakeNavigationRouter().apply { activeEntry.value = ActiveNavigationEntry(detailId, null) }
            val vm = startedVm(key = null, router = router, sourceEntryId = detailId)

            assertNull(vm.state.value)
            assertTrue(vm.isUnavailable.value)
            assertTrue(router.guardedBackEntries.isEmpty())
            vm.onBack()
            assertEquals(listOf(detailId), router.guardedBackEntries)
            assertEquals(0, router.backCount)
        }

    private fun TestScope.reveal(vm: VKDetailVM) {
        requireNotNull(vm.state.value).primaryButton.onClick()
        advanceUntilIdle()
    }

    private fun TestScope.switchToKeyTab(vm: VKDetailVM) {
        requireNotNull(vm.state.value).tabs[1].onClick()
        advanceUntilIdle()
    }

    private fun biometrics(succeeds: Boolean) =
        mockk<BiometricRepository> {
            if (succeeds) {
                coEvery { requestBiometrics(any()) } returns Unit
            } else {
                coEvery { requestBiometrics(any()) } throws BiometricsFailureException()
            }
        }

    private fun TestScope.startedVm(
        type: VKType = VKType.INCOMING,
        key: String? = KEY,
        biometricRepository: BiometricRepository = biometrics(succeeds = true),
        shareQR: ShareQRUseCase = mockk(relaxed = true),
        deleteSharedQRImages: DeleteSharedQRImagesUseCase = mockk(relaxed = true),
        router: FakeNavigationRouter = FakeNavigationRouter(),
        appAccessSession: AppAccessSession = AppAccessSession().apply { unlock() },
        ownerStillCurrent: MutableStateFlow<Boolean> = MutableStateFlow(true),
        sourceEntryId: String? = null,
    ): VKDetailVM {
        val getVK =
            mockk<GetVKUseCase>(relaxed = true) {
                every { watchReview("review-id", type) } returns ownerStillCurrent
                every { isCurrent("review-id", type) } answers { ownerStillCurrent.value }
                every { endReview("review-id") } answers { ownerStillCurrent.value = false }
                every { this@mockk.key("review-id", type) } returns key
            }
        val vm =
            VKDetailVM(
                args = VKDetailArgs(type, "review-id"),
                getVK = getVK,
                shareQR = shareQR,
                deleteSharedQRImages = deleteSharedQRImages,
                biometricRepository = biometricRepository,
                navigationRouter = router,
                appAccessSession = appAccessSession,
                appState = mockk { every { isInForeground } returns flowOf(true) },
                sourceEntryId = sourceEntryId,
            )
        backgroundScope.launch { vm.state.collect { } }
        advanceUntilIdle()
        return vm
    }
}

private const val KEY = "uview1testviewingkeypayload"

private const val LONGER_KEY_PADDING = 40

private class FakeNavigationRouter : NavigationRouter {
    override val activeEntry = MutableStateFlow<ActiveNavigationEntry?>(null)
    var backCount = 0
        private set
    val guardedBackEntries = mutableListOf<String>()
    val forwardedRoutes = mutableListOf<Any>()

    override fun forward(vararg routes: Any) {
        forwardedRoutes.addAll(routes)
    }

    override fun replace(vararg routes: Any) = Unit

    override fun replaceAll(vararg routes: Any) = Unit

    override fun replaceFrom(route: KClass<*>, vararg routes: Any) = Unit

    override fun back() {
        backCount++
    }

    override fun backTo(route: KClass<*>) = Unit

    override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) {
        val command = block(null) as? NavigationCommand.ForEntry ?: return
        if (command.sourceEntryId == activeEntry.value?.id && command.isStillAllowed()) {
            assertEquals(NavigationCommand.Back, command.buildCommand())
            guardedBackEntries += command.sourceEntryId
            command.acknowledge(true)
        }
    }

    override fun backToRoot() = Unit

    override fun observePipeline(): Flow<BaseNavigationCommand> = emptyFlow()
}
