package co.electriccoin.zcash.ui.common.extension

import android.view.ViewStructure
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView

// A manual autofill request can ignore importantForAutofill. Never export the wallet view tree.
internal class WalletContent(activity: ComponentActivity) : FrameLayout(activity) {
    val contentView = ComposeView(activity).also { addView(it) }

    override fun dispatchProvideAutofillStructure(structure: ViewStructure, flags: Int) {
        structure.setChildCount(0)
    }
}
