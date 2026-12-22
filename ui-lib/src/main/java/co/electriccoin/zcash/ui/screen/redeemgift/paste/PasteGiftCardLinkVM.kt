package co.electriccoin.zcash.ui.screen.redeemgift.paste

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.stateIn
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
        if (text.value == value) return
        editVersion++
        text.value = value
    }

    private fun onPasteClick() {
        val pasted = readClipboardText() ?: return
        // Another copy can have identical text and still invalidate a queued exit.
        editVersion++
        pasteOwner = pasted.owner
        text.value = pasted.text.trim()
    }

    /**
     * Opens the redeem screen in place of this one, and clears the clipboard when anything was pasted from it on this
     * screen, so that the secret does not stay there even when the pasted text was edited afterwards. The field's text
     * is cleared too, so that the link does not linger in this view model's memory.
     */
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

    /**
     * Leaves without redeeming. The clipboard is cleared when anything was pasted from it on this screen, as on
     * Continue, so that backing out does not leave the secret there either.
     */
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
