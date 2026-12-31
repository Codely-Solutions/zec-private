package co.electriccoin.zcash.ui.screen.support.model

/** Only version and network details belong alongside the current error. */
data class SupportInfo(
    val appInfo: AppInfo,
    val operatingSystemInfo: OperatingSystemInfo,
) {
    fun toSupportString() = appInfo.toSupportString() + operatingSystemInfo.toSupportString()
}
