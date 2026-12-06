package co.electriccoin.zcash.ui.screen.redeemgift.paste

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.captureWalletScreenAction
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.ClearClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.ClipboardTextIdentity
import co.electriccoin.zcash.ui.common.usecase.NavigateToRedeemGiftCardUseCase
import co.electriccoin.zcash.ui.common.usecase.ReadClipboardTextUseCase
import co.electriccoin.zcash.ui.walletScreenActionChanges
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/**
 * Lets the user paste or type a gift card link and opens the redeem screen for it. The link stays in this view model's
 * memory only: it never goes into a route or the saved instance state, and it is never logged.
 */
class PasteGiftCardLinkVM(
    private val navigateToRedeemGiftCard: NavigateToRedeemGiftCardUseCase,
    private val readClipboardText: ReadClipboardTextUseCase,
    private val clearClipboard: ClearClipboardUseCase,
    private val navigationRouter: NavigationRouter,
    private val appAccess: AppAccessSession,
    private val walletAccess: WalletWriteAccess,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    /** The field's text as entered. */
    private val text = MutableStateFlow("")

    private class PastedGift(val link: String, val owner: ClipboardTextIdentity)

    private var pastedGift: PastedGift? = null
    private var editVersion = 0L

    private var hasContinued = false
    private var continueJob: Job? = null
    private var backJob: Job? = null

    val state: StateFlow<PasteGiftCardLinkState> =
        combine(
            text,
            merge(navigationRouter.walletScreenActionChanges(sourceEntryId, appAccess), walletAccess.admissionChanges),
        ) { value, _ -> createState(value) }.stateIn(viewModel = this, initialValue = createState(text.value))

    /**
     * The gift card link in [text], trimmed, or `null` while [text] is not one.
     */
    private fun linkIn(text: String): String? = text.trim().takeIf(navigateToRedeemGiftCard::isGiftCardLink)

    private fun createState(text: String): PasteGiftCardLinkState {
        val screenOwner = navigationRouter.captureWalletScreenAction(sourceEntryId, appAccess)
        val generation = walletAccess.token()
        val canAct = { screenOwner?.invoke() == true && walletAccess.permits(generation) }
        val isValid = linkIn(text) != null
        return PasteGiftCardLinkState.create(
            text = text,
            isValid = isValid,
            isInvalid = !isValid && !navigateToRedeemGiftCard.isGiftCardLinkStart(text),
            onValueChange = { value -> if (canAct()) onValueChange(value) },
            onPasteClick = { if (canAct()) onPasteClick() },
            onClearClick = { if (canAct()) onValueChange("") },
            onContinueClick = { onContinueClick(canAct) },
            onBack = { onBack(canAct) }
        )
    }

    private fun onValueChange(text: String) {
        if (backJob?.isActive != true && this.text.value != text) {
            editVersion++
            this.text.value = text
        }
    }

    private fun onPasteClick() {
        if (backJob?.isActive == true) return
        val pasted = readClipboardText() ?: return
        pastedGift = pasted.ownership?.let { owner -> linkIn(pasted.text)?.let { PastedGift(it, owner) } }
        editVersion++
        text.value = pasted.text.trim()
    }

    private fun onContinueClick(canAct: () -> Boolean) {
        val actionPending = continueJob?.isActive == true || backJob?.isActive == true
        if (hasContinued || actionPending || !canAct()) return
        val link = linkIn(text.value) ?: return
        val version = editVersion
        val copied = pastedGift
        continueJob = viewModelScope.launch {
            val cleanup = copied?.takeIf { navigateToRedeemGiftCard.hasGiftPayload(it.link) }
            navigateToRedeemGiftCard.replaceGiftCardScanWithRedeem(
                link, sourceEntryId, isStillAllowed = { editVersion == version && canAct() }
            ) {
                hasContinued = true
                clearPasted(cleanup)
                onValueChange("")
            }
        }
    }

    private fun onBack(canAct: () -> Boolean) {
        if (backJob?.isActive == true || !canAct()) return
        continueJob?.cancel()
        val version = ++editVersion
        val copied = pastedGift
        backJob = viewModelScope.launch {
            val cleanup = copied?.takeIf { navigateToRedeemGiftCard.hasGiftPayload(it.link) }
            navigationRouter.commitFrom(sourceEntryId, isStillAllowed = { editVersion == version && canAct() }) {
                if (!hasContinued) clearPasted(cleanup)
                NavigationCommand.Back
            }
        }
    }

    private fun clearPasted(copied: PastedGift?) {
        if (copied != null && pastedGift === copied) {
            pastedGift = null
            clearClipboard(copied.owner)
        }
    }
}
