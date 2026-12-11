package co.electriccoin.zcash.ui.screen.transactionnote.viewmodel

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.repository.TransactionNoteSessionExpiredException
import co.electriccoin.zcash.ui.captureForegroundAction
import co.electriccoin.zcash.ui.discardResultFrom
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
import co.electriccoin.zcash.ui.stageResultFrom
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
    private val sourceEntryId: String,
    private val navigationRouter: NavigationRouter,
    private val getTransactionNote: GetTransactionMetadataUseCase,
    private val createOrUpdateTransactionNote: CreateOrUpdateTransactionNoteUseCase,
    private val deleteTransactionNote: DeleteTransactionNoteUseCase
) : ViewModel() {
    private val editor = MutableStateFlow<NoteEditor>(NoteEditor.Loading)
    private val runningSave = MutableStateFlow<NoteSave?>(null)
    private val closing = MutableStateFlow<Any?>(null)
    private val reopenRequests = MutableStateFlow(0L)
    private val isBusy: Boolean get() = runningSave.value != null || closing.value != null

    val state: StateFlow<TransactionNoteState> =
        combine(editor, runningSave, navigationRouter.activeEntry, closing, reopenRequests) { note, save, entry,
                                                                                                dismissal, reopen ->
            createState(note, save, entry, dismissal != null, reopen)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = createState(editor.value, null, navigationRouter.activeEntry.value, false, 0)
        )

    private fun createState(
        editor: NoteEditor,
        runningSave: NoteSave?,
        displayedEntry: ActiveNavigationEntry?,
        isClosing: Boolean,
        reopenRequest: Long,
    ): TransactionNoteState {
        val ownsDisplay = navigationRouter.captureForegroundAction(sourceEntryId, displayedEntry) ?: { false }
        val ready = editor as? NoteEditor.Ready
        val noteText = ready?.text.orEmpty()
        val isNoteTextTooLong = noteText.length > MAX_NOTE_LENGTH
        val canEdit = ownsDisplay() && !isClosing && runningSave == null
        val canSave = canEdit && !isNoteTextTooLong && noteText.isNotBlank()
        return TransactionNoteState(
            onBack = { onBack(ownsDisplay) },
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
                    onClick = { onBack(ownsDisplay) },
                    isEnabled = canEdit,
                )
            } else {
                ButtonState(
                    text = stringRes(R.string.annotation_add),
                    onClick = { onAddOrUpdateNoteClick(ownsDisplay) },
                    isEnabled = canSave,
                    isLoading = runningSave == NoteSave.SAVE,
                    hapticFeedbackType = HapticFeedbackType.Confirm
                ).takeIf { ready?.hasSavedNote == false }
            },
            secondaryButton =
                ButtonState(
                    text = stringRes(R.string.annotation_save),
                    onClick = { onAddOrUpdateNoteClick(ownsDisplay) },
                    isEnabled = canSave,
                    isLoading = runningSave == NoteSave.SAVE,
                    hapticFeedbackType = HapticFeedbackType.Confirm
                ).takeIf { ready?.hasSavedNote == true },
            negative =
                ButtonState(
                    text = stringRes(R.string.annotation_delete),
                    isEnabled = canEdit,
                    onClick = { onDeleteNoteClick(ownsDisplay) },
                    isLoading = runningSave == NoteSave.DELETE,
                    hapticFeedbackType = HapticFeedbackType.Confirm
                ).takeIf { ready?.hasSavedNote == true },
            isSaving = runningSave != null,
            loadMessage = editor.loadMessage,
            retry = ButtonState(
                text = stringRes(R.string.transaction_note_retry),
                onClick = { if (ownsDisplay()) onRetryLoad() },
            ).takeIf { editor == NoteEditor.Failed },
            reopenRequest = reopenRequest,
        )
    }

    init {
        loadNote()
    }

    private fun onRetryLoad() {
        if (closing.value == null && editor.value == NoteEditor.Failed) loadNote()
    }

    @Suppress("TooGenericExceptionCaught")
    private fun loadNote() {
        val accountUuid = try {
            transactionNote.accountUuid()
        } catch (_: IllegalArgumentException) {
            null
        }
        val token = transactionNote.walletWriteToken
        if (accountUuid == null || token == null) {
            editor.value = NoteEditor.Expired
            return
        }
        editor.value = NoteEditor.Loading
        viewModelScope.launch {
            try {
                val note = getTransactionNote(transactionNote.txId, accountUuid, token)
                editor.value = NoteEditor.Ready(note.orEmpty(), hasSavedNote = note != null)
            } catch (e: CancellationException) {
                throw e
            } catch (_: TransactionNoteSessionExpiredException) {
                editor.value = NoteEditor.Expired
            } catch (e: Exception) {
                Twig.warn(e) { "Unable to load transaction note" }
                editor.value = NoteEditor.Failed
            }
        }
    }

    private fun onAddOrUpdateNoteClick(ownsDisplay: () -> Boolean) {
        val ready = editor.value as? NoteEditor.Ready ?: return
        if (ready.text.isBlank() || ready.text.length > MAX_NOTE_LENGTH) return
        runSave(NoteSave.SAVE, ownsDisplay) {
            createOrUpdateTransactionNote(
                txId = transactionNote.txId,
                note = ready.text,
                accountUuid = checkNotNull(transactionNote.accountUuid()),
                token = checkNotNull(transactionNote.walletWriteToken),
            )
        }
    }

    private fun onDeleteNoteClick(ownsDisplay: () -> Boolean) {
        val ready = editor.value as? NoteEditor.Ready ?: return
        if (!ready.hasSavedNote) return
        runSave(NoteSave.DELETE, ownsDisplay) {
            deleteTransactionNote(
                transactionNote.txId,
                checkNotNull(transactionNote.accountUuid()),
                checkNotNull(transactionNote.walletWriteToken),
            )
        }
    }

    private fun runSave(save: NoteSave, ownsDisplay: () -> Boolean, block: suspend () -> Boolean) {
        if (!ownsDisplay() || isBusy) return
        runningSave.value = save
        viewModelScope.launch {
            try {
                if (block()) {
                    val savedText = (editor.value as? NoteEditor.Ready)?.text.orEmpty().trim()
                    editor.value = when (save) {
                        NoteSave.SAVE -> NoteEditor.Ready(savedText, hasSavedNote = true)
                        NoteSave.DELETE -> NoteEditor.Ready("", hasSavedNote = false)
                    }
                    close(ownsDisplay)
                }
            } finally {
                runningSave.value = null
            }
        }
    }

    private fun onNoteTextChanged(ready: NoteEditor.Ready?, ownsDisplay: () -> Boolean, newValue: String) {
        if (ready == null || !ownsDisplay() || isBusy) return
        editor.update { current ->
            if (current is NoteEditor.Ready) current.copy(text = newValue) else current
        }
    }

    private fun onBack(ownsDisplay: () -> Boolean) {
        if (closing.value != null) return
        if (runningSave.value != null || !ownsDisplay()) {
            reopenRequests.update { it + 1 }
        } else {
            close(ownsDisplay)
        }
    }

    override fun onCleared() {
        navigationRouter.discardResultFrom(sourceEntryId)
        super.onCleared()
    }

    private fun close(ownsDisplay: () -> Boolean) {
        if (!ownsDisplay()) return
        val dismissal = Any()
        closing.value = dismissal
        navigationRouter.stageResultFrom(
            sourceEntryId,
            ownsDisplay,
            onDiscarded = {
                if (closing.compareAndSet(dismissal, null)) reopenRequests.update { it + 1 }
            },
        ) { NavigationCommand.Back }
    }
}

private sealed interface NoteEditor {
    data object Loading : NoteEditor

    data object Failed : NoteEditor

    data object Expired : NoteEditor

    data class Ready(val text: String, val hasSavedNote: Boolean) : NoteEditor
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
