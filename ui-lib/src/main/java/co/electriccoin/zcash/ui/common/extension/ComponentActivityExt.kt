package co.electriccoin.zcash.ui.common.extension

import android.view.ViewGroup
import android.view.ViewStructure
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * Same like [ComponentActivity.setContent] but allows for addition of [ViewCompositionStrategy].
 */
internal fun ComponentActivity.setContentCompat(
    viewCompositionStrategy: ViewCompositionStrategy = ViewCompositionStrategy.DisposeOnDetachedFromWindow,
    parent: CompositionContext? = null,
    content: @Composable () -> Unit
) {
    val container = window.decorView.findViewById<ViewGroup>(android.R.id.content)
    val existingComposeView = (container.getChildAt(0) as? WalletContent)?.contentView

    if (existingComposeView != null) {
        with(existingComposeView) {
            setParentCompositionContext(parent)
            setContent(content)
        }
    } else {
        val root = WalletContent(this)
        root.contentView.apply {
            // Set content and parent **before** setContentView
            // to have ComposeView create the composition on attach
            setViewCompositionStrategy(viewCompositionStrategy)
            setParentCompositionContext(parent)
            setContent(content)
            // Set the view tree owners before setting the content view so that the inflation process
            // and attach listeners will see them already present
            setOwners()
            setContentView(
                root,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }
}

// A manual autofill request can ignore importantForAutofill. Never export the wallet view tree.
private class WalletContent(activity: ComponentActivity) : FrameLayout(activity) {
    val contentView = ComposeView(activity).also { addView(it) }

    override fun dispatchProvideAutofillStructure(structure: ViewStructure, flags: Int) {
        structure.setChildCount(0)
    }
}

private fun ComponentActivity.setOwners() {
    val decorView = window.decorView
    if (decorView.findViewTreeLifecycleOwner() == null) {
        decorView.setViewTreeLifecycleOwner(this)
    }
    if (decorView.findViewTreeViewModelStoreOwner() == null) {
        decorView.setViewTreeViewModelStoreOwner(this)
    }
    if (decorView.findViewTreeSavedStateRegistryOwner() == null) {
        decorView.setViewTreeSavedStateRegistryOwner(this)
    }
}
