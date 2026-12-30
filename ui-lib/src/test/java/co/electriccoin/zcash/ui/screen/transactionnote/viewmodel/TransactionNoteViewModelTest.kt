package co.electriccoin.zcash.ui.screen.transactionnote.viewmodel

import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.repository.TransactionNoteSessionExpiredException
import co.electriccoin.zcash.ui.common.usecase.CreateOrUpdateTransactionNoteUseCase
import co.electriccoin.zcash.ui.common.usecase.DeleteTransactionNoteUseCase
import co.electriccoin.zcash.ui.common.usecase.GetTransactionMetadataUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.transactionnote.TransactionNote
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TransactionNoteViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val owner = AccountUuid.new(ByteArray(16) { 1 })
    private val route = TransactionNote("tx1", owner.toStorageKeyId(), 7L)
    private val load = mockk<GetTransactionMetadataUseCase>()
    private val save = mockk<CreateOrUpdateTransactionNoteUseCase>()
    private val delete = mockk<DeleteTransactionNoteUseCase>()
    private val saveResult = CompletableDeferred<Boolean>()
    private var active = true
    private var closes = 0
    private var acceptsClose = false

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        coEvery { load("tx1", owner, 7L) } returns "stored"
        coEvery { save("tx1", any(), owner, 7L, "stored", any()) } coAnswers { saveResult.await() }
        coEvery { delete("tx1", owner, 7L, "stored", any()) } coAnswers { saveResult.await() }
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun refusedBackDuringLoadKeepsTheOriginalReadAndReopensTheSheet() = runTest(dispatcher) {
        val result = CompletableDeferred<String?>()
        coEvery { load("tx1", owner, 7L) } coAnswers { result.await() }
        val vm = open()
        assertNotNull(vm.state.value.loadMessage)
        vm.state.value.onBack()
        advanceUntilIdle()
        assertEquals(1, closes)
        assertEquals(1L, vm.state.value.reopenRequest)

        result.complete("stored")
        advanceUntilIdle()
        assertNull(vm.state.value.loadMessage)
        assertEquals(stringRes("stored"), vm.state.value.note.value)
        coVerify(exactly = 1) { load("tx1", owner, 7L) }
    }

    @Test
    fun theSameEditorCanRetryAfterAReadFailure() = runTest(dispatcher) {
        coEvery { load("tx1", owner, 7L) } throws IOException()
        val vm = open()
        assertFalse(vm.state.value.note.isEnabled)
        coEvery { load("tx1", owner, 7L) } returns "stored"
        assertNotNull(vm.state.value.retry).onClick()
        advanceUntilIdle()
        assertTrue(vm.state.value.note.isEnabled)
        assertEquals(stringRes("stored"), vm.state.value.note.value)
    }

    @Test
    fun aRestoredNoteWithAnExpiredTokenCanGoBackAndReopen() = runTest(dispatcher) {
        val serializer = TransactionNote.serializer()
        val restored = Json.decodeFromString(serializer, Json.encodeToString(serializer, route))
        coEvery { load("tx1", owner, 7L) } throws TransactionNoteSessionExpiredException()
        coEvery { load("tx1", owner, 0L) } returns "stored"

        val expired = open(restored).state.value
        assertFalse(expired.note.isEnabled)
        assertNull(expired.retry)
        assertEquals(stringRes(co.electriccoin.zcash.ui.R.string.transaction_note_session_expired), expired.loadMessage)
        acceptsClose = true
        assertNotNull(expired.primaryButton).onClick()
        assertEquals(1, closes)

        val reopened = open(route.copy(walletWriteToken = 0L)).state.value
        assertTrue(reopened.note.isEnabled)
        assertEquals(stringRes("stored"), reopened.note.value)
        coVerify(exactly = 1) { load("tx1", owner, 7L) }
        coVerify(exactly = 1) { load("tx1", owner, 0L) }
    }

    @Test
    fun aFailedWriteKeepsItsDraftAndCanBeRetried() = runTest(dispatcher) {
        val vm = open()
        vm.state.value.note.onValueChange("draft")
        advanceUntilIdle()
        val saveDraft = assertNotNull(vm.state.value.secondaryButton)
        saveDraft.onClick()
        advanceUntilIdle()
        saveDraft.onClick()
        assertNotNull(vm.state.value.negative).onClick()
        vm.state.value.onBack()
        assertTrue(vm.state.value.isSaving)
        assertEquals(0, closes)

        saveResult.complete(false)
        advanceUntilIdle()
        assertEquals(stringRes("draft"), vm.state.value.note.value)
        assertFalse(vm.state.value.isSaving)
        coVerify(exactly = 1) { save("tx1", "draft", owner, 7L, "stored", any()) }
        coVerify(exactly = 0) { delete(any(), any(), any(), any(), any()) }

        coEvery { save("tx1", "draft", owner, 7L, "stored", any()) } returns true
        acceptsClose = true
        assertNotNull(vm.state.value.secondaryButton).onClick()
        advanceUntilIdle()
        assertEquals(1, closes)
        coVerify(exactly = 2) { save("tx1", "draft", owner, 7L, "stored", any()) }
    }

    @Test
    fun acknowledgedDeletionAfterRelockStaysClosableOnTheNewVisit() = runTest(dispatcher) {
        val vm = open()
        val old = vm.state.value
        assertNotNull(old.negative).onClick()
        advanceUntilIdle()
        assertTrue(assertNotNull(vm.state.value.negative).isLoading)
        assertFalse(assertNotNull(vm.state.value.secondaryButton).isLoading)

        active = false
        saveResult.complete(true)
        advanceUntilIdle()
        assertEquals(0, closes)
        assertNull(vm.state.value.negative)
        assertEquals(stringRes(""), vm.state.value.note.value)

        acceptsClose = true
        vm.showVisit(TransactionNoteVisit({ true }, ::dismiss))
        advanceUntilIdle()
        old.note.onValueChange("stale")
        old.onBack()
        advanceUntilIdle()
        assertEquals(stringRes(""), vm.state.value.note.value)
        assertEquals(0, closes)
        vm.state.value.onBack()
        assertEquals(1, closes)
    }

    @Test
    fun aLegacyRouteWithNoOwnerCanBeDismissedWithoutReadingAnotherAccountsNote() = runTest(dispatcher) {
        val vm = open(TransactionNote("tx1"))
        assertNotNull(vm.state.value.loadMessage)
        assertNull(vm.state.value.retry)
        acceptsClose = true
        vm.state.value.onBack()
        assertEquals(1, closes)
        coVerify(exactly = 0) { load(any(), any(), any()) }
    }

    private fun TestScope.open(destination: TransactionNote = route): TransactionNoteViewModel {
        val vm = TransactionNoteViewModel(destination, load, save, delete)
        vm.showVisit(TransactionNoteVisit({ active }, ::dismiss))
        backgroundScope.launch { vm.state.collect { } }
        advanceUntilIdle()
        return vm
    }

    private fun dismiss(): Boolean {
        closes++
        return acceptsClose
    }
}
