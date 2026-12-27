package co.electriccoin.zcash.global

import androidx.core.content.FileProvider
import co.electriccoin.zcash.ui.R

/**
 * Shares staged QR images, tax reports and diagnostics through explicit URI grants.
 */
internal class ShareFileProvider : FileProvider(R.xml.share_file_provider_paths)
