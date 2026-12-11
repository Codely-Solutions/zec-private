package co.electriccoin.zcash.ui.screen.transactionnote.viewmodel

import androidx.lifecycle.ViewModelStore
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.PendingNavigation
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.usecase.CreateOrUpdateTransactionNoteUseCase
import co.electriccoin.zcash.ui.common.usecase.DeleteTransactionNoteUseCase
import co.electriccoin.zcash.ui.common.usecase.GetTransactionMetadataUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.transactionnote.TransactionNote
import co.electriccoin.zcash.ui.screen.transactionnote.model.TransactionNoteState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The note sheet running one save at a time and showing loading on the button that started it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TransactionNoteViewModelTest {
    private lateinit var dispatcher: TestDispatcher
    private val owner = AccountUuid.new(ByteArray(16))
    private val route = TransactionNote(TX_ID, owner.toStorageKeyId(), 0)
    private val entry = MutableStateFlow<ActiveNavigationEntry?>(ActiveNavigationEntry("note", null))
    private val pending = PendingNavigation()
    private val navigationRouter = mockk<NavigationRouter> {
        every { activeEntry } returns entry
        every { pendingNavigation } returns pending
    }

    private fun assertBackQueued(expected: Boolean) {
        assertEquals(expected, pending.commands.value["note"]?.buildCommand?.invoke() == NavigationCommand.Back)
    }
    private val saveResult = CompletableDeferred<Boolean>()
    private val metadataRepository =
        mockk<MetadataRepository> {
            coEvery { createOrUpdateTxNote(any(), any(), any(), any()) } coAnswers { saveResult.await() }
            coEvery { deleteTxNote(any(), any(), any()) } coAnswers { saveResult.await() }
        }
    private val createOrUpdate =
        CreateOrUpdateTransactionNoteUseCase(metadataRepository, mockk(relaxed = true))
    private val delete = DeleteTransactionNoteUseCase(metadataRepository, mockk(relaxed = true))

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
    fun repeatedCallbacksDuringAndAfterSaveStartNoOtherWrite() =
        runTest(dispatcher) {
            val vm = startedVm()

            val save = requireNotNull(vm.state().secondaryButton)
            val delete = requireNotNull(vm.state().negative)
            save.onClick()
            advanceUntilIdle()
            save.onClick()
            delete.onClick()
            advanceUntilIdle()

            coVerify(exactly = 1) { metadataRepository.createOrUpdateTxNote(TX_ID, NOTE, owner, 0) }
            coVerify(exactly = 0) { metadataRepository.deleteTxNote(any(), any(), any()) }

            saveResult.complete(true)
            advanceUntilIdle()
            assertFalse(requireNotNull(vm.state().secondaryButton).isLoading)
            save.onClick()
            delete.onClick()
            advanceUntilIdle()
            coVerify(exactly = 1) { metadataRepository.createOrUpdateTxNote(TX_ID, NOTE, owner, 0) }
            coVerify(exactly = 0) { metadataRepository.deleteTxNote(any(), any(), any()) }
            assertBackQueued(true)
        }

    @Test
    fun backIsIgnoredWhileASaveRuns() =
        runTest(dispatcher) {
            val vm = startedVm()

            requireNotNull(vm.state().secondaryButton).onClick()
            advanceUntilIdle()
            vm.state().onBack()
            assertBackQueued(false)

            saveResult.complete(true)
            advanceUntilIdle()
            assertBackQueued(true)
            vm.state().onBack()
            assertBackQueued(true)
        }

    @Test
    fun aFailedSaveRetainsTheDraftAndRetryClosesOnlyAfterAcknowledgement() =
        runTest(dispatcher) {
            val vm = startedVm()
            vm.state().note.onValueChange("Retryable draft")
            advanceUntilIdle()

            val save = requireNotNull(vm.state().secondaryButton)
            save.onClick()
            advanceUntilIdle()
            assertTrue(requireNotNull(vm.state().secondaryButton).isLoading)

            saveResult.complete(false)
            advanceUntilIdle()

            val completed = requireNotNull(vm.state().secondaryButton)
            assertFalse(completed.isLoading)
            assertTrue(completed.isEnabled)
            assertEquals(stringRes("Retryable draft"), vm.state().note.value)
            assertBackQueued(false)
            coEvery { metadataRepository.createOrUpdateTxNote(TX_ID, "Retryable draft", owner, 0) } returns true
            save.onClick()
            advanceUntilIdle()
            coVerify(exactly = 2) { metadataRepository.createOrUpdateTxNote(TX_ID, "Retryable draft", owner, 0) }
            assertBackQueued(true)
            assertFalse(requireNotNull(vm.state().secondaryButton).isEnabled)
        }

    @Test
    fun failedAndThrownDeletionRetainsTheDraftForRetry() = runTest(dispatcher) {
        val vm = startedVm()
        vm.state().note.onValueChange("Unsaved draft")
        advanceUntilIdle()
        val delete = assertNotNull(vm.state().negative)
        coEvery { metadataRepository.deleteTxNote(TX_ID, owner, 0) } throws IOException()
        delete.onClick()
        advanceUntilIdle()
        assertEquals(stringRes("Unsaved draft"), vm.state().note.value)
        assertTrue(assertNotNull(vm.state().negative).isEnabled)
        coEvery { metadataRepository.deleteTxNote(TX_ID, owner, 0) } returns false
        delete.onClick()
        advanceUntilIdle()
        assertBackQueued(false)
        assertEquals(stringRes("Unsaved draft"), vm.state().note.value)
        coEvery { metadataRepository.deleteTxNote(TX_ID, owner, 0) } returns true
        delete.onClick()
        advanceUntilIdle()
        assertBackQueued(true)
        coVerify(exactly = 3) { metadataRepository.deleteTxNote(TX_ID, owner, 0) }
    }

    @Test
    fun thrownSaveRetainsTheDraftAndHeldCallbackCannotWriteAfterBack() = runTest(dispatcher) {
        val vm = startedVm()
        vm.state().note.onValueChange("Unsaved draft")
        advanceUntilIdle()
        val save = assertNotNull(vm.state().secondaryButton)
        coEvery { metadataRepository.createOrUpdateTxNote(any(), any(), owner, 0) } throws IOException()
        save.onClick()
        advanceUntilIdle()
        assertTrue(vm.state().note.isEnabled)
        assertEquals(stringRes("Unsaved draft"), vm.state().note.value)
        assertBackQueued(false)
        vm.state().onBack()
        save.onClick()
        advanceUntilIdle()
        coVerify(exactly = 1) { metadataRepository.createOrUpdateTxNote(TX_ID, "Unsaved draft", owner, 0) }
        assertBackQueued(true)
    }

    @Test
    fun thePressedButtonShowsLoadingUntilTheSaveReturns() =
        runTest(dispatcher) {
            val vm = startedVm()

            val delete = requireNotNull(vm.state().negative)
            val save = requireNotNull(vm.state().secondaryButton)
            delete.onClick()
            advanceUntilIdle()

            assertTrue(requireNotNull(vm.state().negative).isLoading)
            assertFalse(requireNotNull(vm.state().secondaryButton).isLoading)
            assertTrue(vm.state().isSaving)

            saveResult.complete(true)
            advanceUntilIdle()

            assertFalse(vm.state().isSaving)

            assertNull(vm.state().negative)
            assertFalse(vm.state().note.isEnabled)
            delete.onClick()
            save.onClick()
            advanceUntilIdle()
            coVerify(exactly = 1) { metadataRepository.deleteTxNote(TX_ID, owner, 0) }
            coVerify(exactly = 0) { metadataRepository.createOrUpdateTxNote(any(), any(), any(), any()) }
            assertBackQueued(true)
        }

    @Test
    fun aDelayedReadKeepsTheEditorLockedUntilItLoadsTheStoredNote() = runTest(dispatcher) {
        val metadataRead = CompletableDeferred<String?>()
        val vm = startedVm { metadataRead.await() }

        val loading = vm.state()
        assertNotNull(loading.loadMessage)
        assertFalse(loading.note.isEnabled)
        assertNull(loading.primaryButton)
        assertNull(loading.secondaryButton)
        assertNull(loading.negative)
        loading.note.onValueChange("Draft during load")

        metadataRead.complete(NOTE)
        advanceUntilIdle()

        loading.note.onValueChange("Draft from stale callback")
        advanceUntilIdle()
        assertEquals(stringRes(NOTE), vm.state().note.value)
        assertTrue(vm.state().note.isEnabled)
        assertNull(vm.state().loadMessage)
        assertNotNull(vm.state().secondaryButton)
        assertNotNull(vm.state().negative)
    }

    @Test
    fun aReadFailureOffersRetryAndAnEmptyResultAllowsAddingANote() = runTest(dispatcher) {
        var reads = 0
        val vm = startedVm {
            if (++reads == 1) throw IOException("read failed")
            null
        }

        val failed = vm.state()
        assertNotNull(failed.loadMessage)
        assertFalse(failed.note.isEnabled)
        assertNull(failed.primaryButton)
        val retry = assertNotNull(failed.retry)
        retry.onClick()
        retry.onClick()
        advanceUntilIdle()

        val add = assertNotNull(vm.state().primaryButton)
        assertFalse(add.isEnabled)
        add.onClick()
        coVerify(exactly = 0) { createOrUpdate(any(), any(), any(), any()) }
        assertNull(vm.state().negative)
        vm.state().note.onValueChange("New draft")
        advanceUntilIdle()
        val save = assertNotNull(vm.state().primaryButton)
        assertTrue(save.isEnabled)
        save.onClick()
        saveResult.complete(true)
        advanceUntilIdle()

        coVerify(exactly = 1) { metadataRepository.createOrUpdateTxNote(TX_ID, "New draft", owner, 0) }
        assertEquals(2, reads)
    }

    @Test
    fun aRetainedSaveCallbackCannotWriteAfterLeavingTheSheet() = runTest(dispatcher) {
        val vm = startedVm()
        val previous = assertNotNull(vm.state().secondaryButton)
        vm.state().onBack()
        previous.onClick()
        advanceUntilIdle()

        assertBackQueued(true)
        coVerify(exactly = 0) { metadataRepository.createOrUpdateTxNote(any(), any(), any(), any()) }
    }

    @Test
    fun aDiscardedBackDoesNotCancelThePendingNoteRead() = runTest(dispatcher) {
        val noteRead = CompletableDeferred<String?>()
        val vm = startedVm { noteRead.await() }
        vm.state().onBack()
        val oldBack = assertNotNull(pending.commands.value["note"])
        entry.value = ActiveNavigationEntry("note", null, foregroundActivation = 1)
        assertFalse(oldBack.isStillAllowed())
        pending.discard(oldBack)
        noteRead.complete(NOTE)
        advanceUntilIdle()

        assertTrue(vm.state().note.isEnabled)
        assertEquals(stringRes(NOTE), vm.state().note.value)
        assertEquals(1L, vm.state().reopenRequest)
        advanceUntilIdle()
    }

    @Test
    fun aBackRenderedBeforeForegroundLossRequestsReopenWithoutNavigation() = runTest(dispatcher) {
        val vm = startedVm()
        val oldBack = vm.state().onBack
        entry.value = ActiveNavigationEntry("note", null, foregroundActivation = 1)
        oldBack()
        advanceUntilIdle()
        assertBackQueued(false)
        assertEquals(1L, vm.state().reopenRequest)
        vm.state().onBack()
        assertBackQueued(true)
    }

    @Test
    fun clearingTheEditorDiscardsItsQueuedBack() = runTest(dispatcher) {
        val vm = startedVm()
        val store = ViewModelStore()
        store.put("note", vm)
        vm.state().onBack()
        assertBackQueued(true)
        store.clear()
        assertBackQueued(false)
    }

    private fun TestScope.startedVm(readNote: suspend () -> String? = { NOTE }): TransactionNoteViewModel {
        val vm = TransactionNoteViewModel(
            transactionNote = route,
            sourceEntryId = "note",
            navigationRouter = navigationRouter,
            getTransactionNote = mockk {
                coEvery { this@mockk.invoke(TX_ID, owner, 0) } coAnswers { readNote() }
            },
            createOrUpdateTransactionNote = createOrUpdate,
            deleteTransactionNote = delete,
        )
        backgroundScope.launch { vm.state.collect { } }
        advanceUntilIdle()
        return vm
    }

    private fun TransactionNoteViewModel.state(): TransactionNoteState = state.value

    private companion object {
        const val TX_ID = "tx1"
        const val NOTE = "note"
    }
}
