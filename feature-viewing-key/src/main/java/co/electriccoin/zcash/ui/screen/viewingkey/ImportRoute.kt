package co.electriccoin.zcash.ui.screen.viewingkey

import co.electriccoin.zcash.ui.common.usecase.SubmitViewOnlyKeyResult
import co.electriccoin.zcash.ui.screen.connecthw.HWWalletEnrollment
import co.electriccoin.zcash.ui.screen.connecthw.date.HWDateArgs
import co.electriccoin.zcash.ui.screen.viewingkey.alreadyimported.AlreadyImportedVKArgs

internal fun SubmitViewOnlyKeyResult.nextRoute(): Any? = when (this) {
    is SubmitViewOnlyKeyResult.Accepted -> HWDateArgs(HWWalletEnrollment.ViewOnly(id))
    SubmitViewOnlyKeyResult.AlreadyImported -> AlreadyImportedVKArgs
    SubmitViewOnlyKeyResult.Invalid -> null
}
