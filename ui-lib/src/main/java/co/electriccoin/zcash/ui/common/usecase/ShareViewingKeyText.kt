package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import android.content.Intent
import android.widget.Toast
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class ShareViewingKeyText(private val context: Context, private val access: WalletWriteAccess) {
    suspend operator fun invoke(key: String, allowed: () -> Boolean) =
        context.shareWalletText(
            access, key, R.string.exportViewingKey_share_picker_title, R.string.exportViewingKey_share_failed, allowed
        )
}

internal suspend fun Context.shareWalletText(
    access: WalletWriteAccess,
    text: String,
    title: Int,
    failure: Int,
    allowed: () -> Boolean,
) {
    val token = access.token()
    withContext(Dispatchers.Main.immediate) {
        access.write(token) {
            if (!allowed()) return@write
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            val chooser = Intent.createChooser(send, getString(title)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (access.permits(token) && allowed()) {
                runCatchingRecoverable { startActivity(chooser) }.onFailure {
                    Toast.makeText(this@shareWalletText, failure, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
