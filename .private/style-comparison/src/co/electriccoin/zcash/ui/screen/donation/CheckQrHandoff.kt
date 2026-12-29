package co.electriccoin.zcash.ui.screen.donation

import android.app.Application
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import co.electriccoin.zcash.ui.common.provider.GetVersionInfoProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.ShareImageUseCase
import co.electriccoin.zcash.ui.common.usecase.ShareQRUseCase
import co.electriccoin.zcash.ui.design.util.stringRes

// Keep this fixed synthetic check inside the debug host. Never launch another app.
@Composable
@Suppress("DEPRECATION")
internal fun CheckQrHandoff() {
    val app = LocalContext.current.applicationContext as Application
    val result = remember { mutableStateOf("Checking QR file") }
    LaunchedEffect(app) {
        var received: Uri? = null
        val sink = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                check(intent.action == Intent.ACTION_CHOOSER)
                val send = checkNotNull(intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
                check(send.action == Intent.ACTION_SEND && send.type == "image/png")
                check(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
                check(send.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION == 0)
                val uri = checkNotNull(send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
                check(uri == send.clipData?.getItemAt(0)?.uri && uri.authority == app.packageName + ".provider")
                received = uri
            }
        }
        val image = ShareImageUseCase(sink, GetVersionInfoProvider(app), WalletWriteAccess())
        val sent = ShareQRUseCase(image, sink)("synthetic", null, stringRes("Test"), "zcash_address_qr_")
        val verified = sent && received?.let { uri ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } != null
            }
        } == true
        result.value = if (verified) "QR file verified" else "QR file unavailable"
    }
    Text(result.value)
}
