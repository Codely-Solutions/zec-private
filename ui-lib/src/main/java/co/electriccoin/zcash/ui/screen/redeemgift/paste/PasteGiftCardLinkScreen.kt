package co.electriccoin.zcash.ui.screen.redeemgift.paste

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.common.compose.ObserveFieldPaste
import co.electriccoin.zcash.ui.common.compose.SecureScreen
import co.electriccoin.zcash.ui.screen.redeemgift.GiftScreenOrigin
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel

@Composable
internal fun PasteGiftCardLinkScreen(origin: GiftScreenOrigin) {
    // The pasted link is a spending secret: keep it out of screenshots, screen recordings and the recents thumbnail.
    SecureScreen()
    val vm = koinViewModel<PasteGiftCardLinkVM>()
    SideEffect { vm.display(origin) }
    val state = vm.state.collectAsStateWithLifecycle().value
    BackHandler(onBack = state.onBack)
    ObserveFieldPaste(vm.fieldPaste) { PasteGiftCardLinkView(state) }
}

/**
 * The screen where the user pastes or types a gift card link. The link is held only by the screen's view model, never
 * in this route, since routes are saved into the instance state and the link carries a spending secret.
 */
@Serializable
data object PasteGiftCardLinkArgs
