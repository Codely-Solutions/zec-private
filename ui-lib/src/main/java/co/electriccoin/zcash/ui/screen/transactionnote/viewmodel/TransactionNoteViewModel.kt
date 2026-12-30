package co.electriccoin.zcash.ui.screen.transactionnote.viewmodel

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.repository.TransactionNoteSessionExpiredException
import co.electriccoin.zcash.ui.common.usecase.CreateOrUpdateTransactionNoteUseCase
import co.electriccoin.zcash.ui.common.usecase.DeleteTransactionNoteUseCase
import co.electriccoin.zcash.ui.common.usecase.GetTransactionMetadataUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.TextFieldState
import co.electriccoin.zcash.ui.design.util.StringResourceColor
import co.electriccoin.zcash.ui.design.util.StyledStringStyle
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.withStyle
import co.electriccoin.zcash.ui.screen.transactionnote.TransactionNote
import co.electriccoin.zcash.ui.screen.transactionnote.model.TransactionNoteState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal class TransactionNoteViewModel(
    private val transactionNote: TransactionNote,
    private val getTransactionNote: GetTransactionMetadataUseCase,
    private val createOrUpdateTransactionNote: CreateOrUpdateTransactionNoteUseCase,
    private val deleteTransactionNote: DeleteTransactionNoteUseCase
) : ViewModel() {
    private val editor = MutableStateFlow<NoteEditor>(NoteEditor.Loading)
    private val runningSave = MutableStateFlow<NoteSave?>(null)
    private val displayedVisit = MutableStateFlow<TransactionNoteVisit?>(null)
    private val reopenRequests = MutableStateFlow(0L)

    val state: StateFlow<TransactionNoteState> =
        combine(editor, runningSave, displayedVisit, reopenRequests, ::createState).stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = createState(editor.value, null, null, 0)
        )

    private fun createState(
        editor: NoteEditor,
        runningSave: NoteSave?,
        visit: TransactionNoteVisit?,
        reopenRequest: Long,
    ): TransactionNoteState {
        val ownsDisplay = visit?.isCurrent ?: { false }
        val ready = editor as? NoteEditor.Ready
        val noteText = ready?.text.orEmpty()
        val isNoteTextTooLong = noteText.length > MAX_NOTE_LENGTH
        val canEdit = ownsDisplay() && runningSave == null
        val canSave = canEdit && !isNoteTextTooLong && noteText.isNotBlank()
        return TransactionNoteState(
            onBack = { onBack(visit) },
            title =
                if (ready?.hasSavedNote != true) {
                    stringRes(R.string.annotation_addArticle)
                } else {
                    stringRes(R.string.annotation_edit)
                },
            note =
                TextFieldState(
                    value = stringRes(noteText),
                    error = stringRes("").takeIf { isNoteTextTooLong },
                    isEnabled = ready != null && canEdit,
                    onValueChange = { onNoteTextChanged(ready, ownsDisplay, it) },
                ),
            noteCharacters =
                stringRes(R.string.transaction_note_max_length, noteText.length.toString())
                    .withStyle(
                        StyledStringStyle(
                            color = if (isNoteTextTooLong) StringResourceColor.NEGATIVE else StringResourceColor.PRIMARY
                        )
                    ),
            primaryButton = if (editor == NoteEditor.Expired) {
                ButtonState(
                    text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_back),
                    onClick = { onBack(visit) },
                    isEnabled = ownsDisplay(),
                )
            } else {
                ButtonState(
                    text = stringRes(R.string.annotation_add),
                    onClick = { onAddOrUpdateNoteClick(visit) },
                    isEnabled = canSave,
                    isLoading = runningSave == NoteSave.SAVE,
                    hapticFeedbackType = HapticFeedbackType.Confirm
                ).takeIf { ready?.hasSavedNote == false }
            },
            secondaryButton =
                ButtonState(
                    text = stringRes(R.string.annotation_save),
                    onClick = { onAddOrUpdateNoteClick(visit) },
                    isEnabled = canSave,
                    isLoading = runningSave == NoteSave.SAVE,
                    hapticFeedbackType = HapticFeedbackType.Confirm
                ).takeIf { ready?.hasSavedNote == true },
            negative =
                ButtonState(
                    text = stringRes(R.string.annotation_delete),
                    isEnabled = canEdit,
                    onClick = { onDeleteNoteClick(visit) },
                    isLoading = runningSave == NoteSave.DELETE,
                    hapticFeedbackType = HapticFeedbackType.Confirm
                ).takeIf { ready?.hasSavedNote == true },
            isSaving = runningSave != null,
            loadMessage = editor.loadMessage,
            retry = ButtonState(
                text = stringRes(R.string.transaction_note_retry),
                onClick = { if (ownsDisplay()) onRetryLoad() },
                isEnabled = ownsDisplay(),
            ).takeIf {
                editor == NoteEditor.Failed && transactionNote.accountKeyId != null &&
                    transactionNote.walletWriteToken != null
            },
            reopenRequest = reopenRequest,
        )
    }

    init {
        loadNote()
    }

    fun showVisit(visit: TransactionNoteVisit) {
        displayedVisit.value = visit
    }

    fun hideVisit(visit: TransactionNoteVisit) {
        displayedVisit.compareAndSet(visit, null)
    }

    private fun onRetryLoad() {
        if (editor.value == NoteEditor.Failed) loadNote()
    }

    @Suppress("TooGenericExceptionCaught")
    private fun loadNote() {
        editor.value = NoteEditor.Loading
        viewModelScope.launch {
            try {
                val accountUuid = checkNotNull(transactionNote.accountUuid())
                val token = checkNotNull(transactionNote.walletWriteToken)
                val note = getTransactionNote(transactionNote.txId, accountUuid, token)
                editor.value = NoteEditor.Ready(note.orEmpty(), note)
            } catch (e: CancellationException) {
                editor.value = NoteEditor.Failed
                throw e
            } catch (_: TransactionNoteSessionExpiredException) {
                editor.value = NoteEditor.Expired
            } catch (e: Exception) {
                Twig.warn { "Unable to load transaction note: ${e.javaClass.simpleName}" }
                editor.value = NoteEditor.Failed
            }
        }
    }

    private fun onAddOrUpdateNoteClick(visit: TransactionNoteVisit?) {
        val ready = editor.value as? NoteEditor.Ready ?: return
        if (ready.text.isBlank() || ready.text.length > MAX_NOTE_LENGTH) return
        runSave(NoteSave.SAVE, visit) { ownsDisplay ->
            createOrUpdateTransactionNote(
                txId = transactionNote.txId,
                note = ready.text,
                accountUuid = checkNotNull(transactionNote.accountUuid()),
                token = checkNotNull(transactionNote.walletWriteToken),
                expected = ready.original,
                isStillDisplayed = ownsDisplay,
            )
        }
    }

    private fun onDeleteNoteClick(visit: TransactionNoteVisit?) {
        val ready = editor.value as? NoteEditor.Ready ?: return
        if (!ready.hasSavedNote) return
        runSave(NoteSave.DELETE, visit) { ownsDisplay ->
            deleteTransactionNote(
                transactionNote.txId,
                checkNotNull(transactionNote.accountUuid()),
                checkNotNull(transactionNote.walletWriteToken),
                ready.original,
                ownsDisplay,
            )
        }
    }

    private fun runSave(
        save: NoteSave,
        visit: TransactionNoteVisit?,
        block: suspend (() -> Boolean) -> Boolean,
    ) {
        if (visit == null || !visit.isCurrent() || runningSave.value != null) return
        runningSave.value = save
        viewModelScope.launch {
            try {
                if (!visit.isCurrent()) return@launch
                if (block(visit.isCurrent)) {
                    val savedText = (editor.value as? NoteEditor.Ready)?.text.orEmpty().trim()
                    editor.value = when (save) {
                        NoteSave.SAVE -> NoteEditor.Ready(savedText, savedText)
                        NoteSave.DELETE -> NoteEditor.Ready("", null)
                    }
                    if (visit.isCurrent() && !visit.dismiss()) reopenRequests.update { it + 1 }
                }
            } finally {
                runningSave.value = null
            }
        }
    }

    private fun onNoteTextChanged(ready: NoteEditor.Ready?, ownsDisplay: () -> Boolean, newValue: String) {
        if (ready == null || !ownsDisplay() || runningSave.value != null) return
        editor.update { current ->
            if (current is NoteEditor.Ready) current.copy(text = newValue) else current
        }
    }

    private fun onBack(visit: TransactionNoteVisit?) {
        if (runningSave.value != null || visit?.isCurrent() != true || !visit.dismiss()) {
            reopenRequests.update { it + 1 }
        }
    }
}

internal class TransactionNoteVisit(
    val isCurrent: () -> Boolean,
    val dismiss: () -> Boolean,
)

private sealed interface NoteEditor {
    data object Loading : NoteEditor

    data object Failed : NoteEditor

    data object Expired : NoteEditor

    data class Ready(val text: String, val original: String?) : NoteEditor {
        val hasSavedNote get() = original != null
    }
}

private val NoteEditor.loadMessage
    get() = when (this) {
        NoteEditor.Loading -> stringRes(R.string.transaction_note_loading)
        NoteEditor.Failed -> stringRes(R.string.transaction_note_load_failed)
        NoteEditor.Expired -> stringRes(R.string.transaction_note_session_expired)
        is NoteEditor.Ready -> null
    }

private const val MAX_NOTE_LENGTH = 90

/**
 * Which note button started the running save.
 */
private enum class NoteSave {
    SAVE,
    DELETE
}
