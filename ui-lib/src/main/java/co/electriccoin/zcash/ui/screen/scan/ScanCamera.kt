package co.electriccoin.zcash.ui.screen.scan

import android.content.pm.PackageManager

internal fun PackageManager.hasScanCamera() = hasSystemFeature(PackageManager.FEATURE_CAMERA)
