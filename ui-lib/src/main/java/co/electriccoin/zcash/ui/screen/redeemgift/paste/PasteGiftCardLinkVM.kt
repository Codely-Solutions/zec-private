package co.electriccoin.zcash.ui.screen.redeemgift.paste

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.repository.GiftCardSecretDetector
import co.electriccoin.zcash.ui.common.compose.FieldPaste
import co.electriccoin.zcash.ui.common.usecase.ClearClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToRedeemGiftCardUseCase
import co.electriccoin.zcash.ui.common.usecase.PasteOwner
import co.electriccoin.zcash.ui.common.usecase.ReadClipboardTextUseCase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import co.electriccoin.zcash.ui.screen.redeemgift.GiftScreenOrigin
import co.electriccoin.zcash.ui.screen.redeemgift.navigateFromGiftVisit
import kotlinx.coroutines.flow.combine

/**
 * Lets the user paste or type a gift card link and opens the redeem screen for it. The link stays in this view model's
 * memory only: it never goes into a route or the saved instance state, and it is never logged.
 */
class PasteGiftCardLinkVM(
    private val navigateToRedeemGiftCard: NavigateToRedeemGiftCardUseCase,
    private val readClipboardText: ReadClipboardTextUseCase,
    private val clearClipboard: ClearClipboardUseCase,
    private val navigationRouter: NavigationRouter,
) : ViewModel() {
    /** The field's text as entered. */
    private val text = MutableStateFlow("")

    internal val fieldPaste = FieldPaste()
    private var pasteOwner: PasteOwner? = null

    private var hasContinued = false
    private var editVersion = 0
    private val origin = MutableStateFlow<GiftScreenOrigin?>(null)

    internal fun display(origin: GiftScreenOrigin) {
        this.origin.value = origin
    }

    val state: StateFlow<PasteGiftCardLinkState> =
        combine(text, origin, ::createState).stateIn(viewModel = this, initialValue = createState(text.value, null))

    /**
     * The gift card link in [text], trimmed, or `null` while [text] is not one.
     */
    private fun linkIn(text: String): String? = text.trim().takeIf(navigateToRedeemGiftCard::isGiftCardLink)

    private fun createState(text: String, origin: GiftScreenOrigin?): PasteGiftCardLinkState {
        val isValid = linkIn(text) != null
        return PasteGiftCardLinkState.create(
            text = text,
            isValid = isValid,
            isInvalid = !isValid && !navigateToRedeemGiftCard.isGiftCardLinkStart(text),
            onValueChange = { if (origin?.permits?.invoke() == true) onValueChange(it) },
            onPasteClick = { if (origin?.permits?.invoke() == true) onPasteClick() },
            onClearClick = { if (origin?.permits?.invoke() == true) onValueChange("") },
            onContinueClick = { if (origin != null) onContinueClick(origin) },
            onBack = { if (origin != null) onBack(origin) },
        )
    }

    private fun onValueChange(value: String) {
        val owner = fieldPaste.take(value)?.takeIf { containsGift(value) }
        if (text.value == value && owner == null) return
        if (owner != null) pasteOwner = owner
        editVersion++
        text.value = value
    }

    // A pasted message can include a gift even when the user still needs to remove surrounding text.
    private fun containsGift(value: String) = GiftCardSecretDetector.containsPastedGift(value)

    private fun onPasteClick() {
        fieldPaste.onRead(null)
        val pasted = readClipboardText() ?: return
        // Another copy can have identical text and still invalidate a queued exit.
        editVersion++
        pasteOwner = pasted.owner?.takeIf { containsGift(pasted.text) }
        text.value = pasted.text.trim()
    }

    /** Clear the originally pasted gift even if the user corrected it before continuing. */
    private fun onContinueClick(origin: GiftScreenOrigin) {
        if (hasContinued || !origin.permits()) return
        val link = linkIn(text.value) ?: return
        val version = editVersion
        val permits = { !hasContinued && editVersion == version && origin.permits() }
        navigateToRedeemGiftCard.replaceGiftCardScanWithRedeem(link, viewModelScope, origin.entryId, permits) {
            hasContinued = true
            clearPasted()
            onValueChange("")
        }
    }

    private fun onBack(origin: GiftScreenOrigin) {
        if (!origin.permits()) return
        val version = ++editVersion
        val permits = { editVersion == version && origin.permits() }
        navigationRouter.navigateFromGiftVisit(viewModelScope, origin.entryId, permits) {
            if (!hasContinued) clearPasted()
            NavigationCommand.Back
        }
    }

    /** Only the last explicitly pasted clip is eligible for removal. */
    private fun clearPasted() {
        val owner = pasteOwner ?: return
        pasteOwner = null
        clearClipboard(owner)
    }
}
