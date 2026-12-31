package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import co.electriccoin.zcash.spackle.getPackageInfoCompatSuspend
import co.electriccoin.zcash.ui.screen.support.model.AppInfo
import co.electriccoin.zcash.ui.screen.support.model.OperatingSystemInfo
import co.electriccoin.zcash.ui.screen.support.model.SupportInfo

class GetSupportUseCase(private val context: Context) {
    suspend operator fun invoke(): SupportInfo {
        val app = context.applicationContext
        val pkg = app.packageManager.getPackageInfoCompatSuspend(app.packageName, 0L)
        return SupportInfo(AppInfo.new(pkg, app), OperatingSystemInfo.new())
    }
}
