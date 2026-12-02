package co.electriccoin.zcash.ui.screen.exportvk.confirm

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.BaseNavigationCommand
import co.electriccoin.zcash.ui.CustomNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationRouterImpl
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.VKType
import co.electriccoin.zcash.ui.common.usecase.GetVKUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.exportvk.ExportVKArgs
import co.electriccoin.zcash.ui.screen.exportvk.detail.VKDetailArgs
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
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
 * The Full Viewing Key consent sheet (MOB-1883): the three acknowledgements are shown unchecked in their
 * agreed order, Export Key unlocks only once all of them are checked, unchecking any of them locks it again,
 * Export replaces the sheet and the chooser beneath it with the export screen and Cancel simply dismisses.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ExportVKConfirmVMTest {
    private lateinit var dispatcher: TestDispatcher

    @BeforeTest
    fun setUp() {
        dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun consentCheckboxesCarryTheThreeDisclaimersInOrder() =
        runTest(dispatcher) {
            val vm = startedVm()

            val state = requireNotNull(vm.state.value)
            assertEquals(
                listOf(
                    stringRes(R.string.exportViewingKey_confirm_check_reveals),
                    stringRes(R.string.exportViewingKey_confirm_check_trust),
                    stringRes(R.string.exportViewingKey_confirm_check_undone)
                ),
                state.checkboxes.map { it.title }
            )
            assertTrue(state.checkboxes.none { it.isChecked })
        }

    @Test
    fun exportIsDisabledUntilAllThreeAreChecked() =
        runTest(dispatcher) {
            val vm = startedVm()

            assertEquals(3, requireNotNull(vm.state.value).checkboxes.size)
            assertFalse(requireNotNull(requireNotNull(vm.state.value).exportButton).isEnabled)

            check(vm, 0)
            check(vm, 1)
            assertFalse(requireNotNull(requireNotNull(vm.state.value).exportButton).isEnabled)

            check(vm, 2)
            val state = requireNotNull(vm.state.value)
            assertTrue(state.checkboxes.all { it.isChecked })
            assertTrue(requireNotNull(state.exportButton).isEnabled)
        }

    @Test
    fun uncheckingDisablesExportAgain() =
        runTest(dispatcher) {
            val vm = startedVm()
            check(vm, 0)
            check(vm, 1)
            check(vm, 2)

            check(vm, 1)

            val state = requireNotNull(vm.state.value)
            assertEquals(listOf(true, false, true), state.checkboxes.map { it.isChecked })
            assertFalse(requireNotNull(state.exportButton).isEnabled)
        }

    @Test
    fun exportReplacesTheSheetWithTheFullKeyExportScreen() =
        runTest(dispatcher) {
            val router = FakeNavigationRouter()
            val vm = startedVm(router)
            check(vm, 0)
            check(vm, 1)
            check(vm, 2)

            requireNotNull(requireNotNull(vm.state.value).exportButton).onClick()
            runCurrent()

            assertEquals(
                ExportVKArgs::class to listOf<Any>(VKDetailArgs(VKType.FULL, "review-id")), router.replacedFrom.single()
            )
            assertTrue(router.replacedRoutes.isEmpty())
            assertTrue(router.forwardedRoutes.isEmpty())
        }

    @Test
    fun cancelAndBackDismiss() =
        runTest(dispatcher) {
            val router = FakeNavigationRouter()
            val vm = startedVm(router)

            requireNotNull(vm.state.value).cancelButton.onClick()
            requireNotNull(vm.state.value).onBack()
            runCurrent()

            assertEquals(2, router.backCount)
            assertTrue(router.replacedFrom.isEmpty())
        }

    @Test
    fun accountChangeRejectsThePreviouslyEnabledConsentAction() = runTest(dispatcher) {
        val router = FakeNavigationRouter()
        val ownerStillCurrent = MutableStateFlow(true)
        val vm = startedVm(router, ownerStillCurrent)
        repeat(3) { check(vm, it) }
        val previous = requireNotNull(requireNotNull(vm.state.value).exportButton)
        assertTrue(previous.isEnabled)

        ownerStillCurrent.value = false
        previous.onClick()
        advanceUntilIdle()
        val unavailable = requireNotNull(vm.state.value)
        assertNull(unavailable.exportButton)
        assertTrue(unavailable.checkboxes.isEmpty())
        assertTrue(router.replacedFrom.isEmpty())
    }

    @Test
    fun approvalAndCancellationRespectTheEntryAtDelivery() = runTest(dispatcher) {
        val router = NavigationRouterImpl()
        val observer = router.registerEntryObserver()
        val consent = ActiveNavigationEntry("consent", null)
        val detail = ActiveNavigationEntry("detail", null)
        val commands = mutableListOf<CustomNavigationCommand>()
        backgroundScope.launch {
            router.observePipeline().collect { commands += assertIs<CustomNavigationCommand>(it) }
        }
        val authorization = mockk<GetVKUseCase>(relaxed = true) {
            every { watchReview("review-id", VKType.FULL) } returns MutableStateFlow(true)
            every { approveFullKey("review-id") } returns true
        }
        observer.update(consent)
        val vm = startedVm(router, origin = consent.id, authorization = authorization)
        repeat(3) { check(vm, it) }
        val previous = requireNotNull(vm.state.value)
        val export = requireNotNull(previous.exportButton)

        export.onClick()
        runCurrent()
        observer.update(detail)
        val detailBackstack = mockk<NavBackStackEntry> { every { id } returns detail.id }
        assertNull(commands.single().block(detailBackstack))
        previous.onBack()
        runCurrent()
        verify(exactly = 0) { authorization.approveFullKey(any()) }
        verify(exactly = 0) { authorization.endReview(any()) }
        assertEquals(1, commands.size)

        observer.update(consent)
        export.onClick()
        runCurrent()
        val consentBackstack = mockk<NavBackStackEntry> { every { id } returns consent.id }
        val accepted = assertIs<NavigationCommand.ForEntry>(commands.last().block(consentBackstack))
        assertTrue(accepted.isStillAllowed())
        assertEquals(
            NavigationCommand.ReplaceFrom(ExportVKArgs::class, listOf(VKDetailArgs(VKType.FULL, "review-id"))),
            accepted.buildCommand(),
        )
        observer.update(detail)
        accepted.acknowledge(true)
        previous.onBack()
        runCurrent()
        verify(exactly = 1) { authorization.approveFullKey("review-id") }
        verify(exactly = 0) { authorization.endReview(any()) }
        observer.close()
    }

    private fun TestScope.check(
        vm: ExportVKConfirmVM,
        index: Int
    ) {
        requireNotNull(vm.state.value).checkboxes[index].onClick()
        advanceUntilIdle()
    }

    private fun TestScope.startedVm(
        router: NavigationRouter = FakeNavigationRouter(),
        ownerStillCurrent: MutableStateFlow<Boolean> = MutableStateFlow(true),
        origin: String? = null,
        authorization: GetVKUseCase = mockk(relaxed = true) {
            every { watchReview("review-id", VKType.FULL) } returns ownerStillCurrent
            every { approveFullKey("review-id") } answers { ownerStillCurrent.value }
        },
    ): ExportVKConfirmVM {
        val vm = ExportVKConfirmVM(
            args = ExportVKConfirmArgs("review-id"),
            navigationRouter = router,
            getVK = authorization,
            sourceEntryId = origin,
        )
        backgroundScope.launch { vm.state.collect { } }
        advanceUntilIdle()
        return vm
    }
}

private class FakeNavigationRouter : NavigationRouter {
    var backCount = 0
        private set
    val forwardedRoutes = mutableListOf<Any>()
    val replacedRoutes = mutableListOf<Any>()
    val replacedFrom = mutableListOf<Pair<KClass<*>, List<Any>>>()

    override fun forward(vararg routes: Any) {
        forwardedRoutes.addAll(routes)
    }

    override fun replace(vararg routes: Any) {
        replacedRoutes.addAll(routes)
    }

    override fun replaceAll(vararg routes: Any) = Unit

    override fun replaceFrom(route: KClass<*>, vararg routes: Any) {
        replacedFrom += route to routes.toList()
    }

    override fun back() {
        backCount++
    }

    override fun backTo(route: KClass<*>) = Unit

    override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) = Unit

    override fun backToRoot() = Unit

    override fun observePipeline(): Flow<BaseNavigationCommand> = emptyFlow()
}
