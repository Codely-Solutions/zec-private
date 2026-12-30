package co.electriccoin.zcash.ui.common.extension

import android.content.Context
import android.view.ViewStructure
import android.widget.FrameLayout
import androidx.compose.ui.platform.ComposeView

// A manual autofill request can ignore importantForAutofill. Never export the wallet view tree.
internal class WalletContent(context: Context) : FrameLayout(context) {
    val contentView = ComposeView(context).also { addView(it) }

    override fun dispatchProvideAutofillStructure(structure: ViewStructure, flags: Int) {
        structure.setChildCount(0)
    }
}
