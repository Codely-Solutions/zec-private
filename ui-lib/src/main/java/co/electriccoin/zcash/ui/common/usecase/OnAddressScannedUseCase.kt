package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.deliverFromVisit
import co.electriccoin.zcash.ui.common.model.AccountOperationUnsupportedException
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.contact.AddZashiABContactArgs
import co.electriccoin.zcash.ui.screen.scan.ScanArgs
import co.electriccoin.zcash.ui.screen.scan.ScanFlow.ADDRESS_BOOK
import co.electriccoin.zcash.ui.screen.scan.ScanFlow.HOMEPAGE
import co.electriccoin.zcash.ui.screen.scan.ScanFlow.SEND
import co.electriccoin.zcash.ui.screen.send.Send

class OnAddressScannedUseCase(
    private val navigationRouter: NavigationRouter,
    private val prefillSend: PrefillSendUseCase,
    private val error: NavigateToErrorUseCase,
) {
    /**
     * An address scanned from home opens the send form, so an account that cannot spend gets the
     * unsupported-operation error in place of the scanner instead.
     */
    internal suspend operator fun invoke(
        address: String,
        addressType: AddressType,
        scanArgs: ScanArgs,
        origin: PaymentReviewOrigin?,
    ): Boolean {
        require(addressType is AddressType.Valid)
        return when {
            scanArgs.flow == ADDRESS_BOOK -> {
                navigationRouter.replace(AddZashiABContactArgs(address))
                true
            }
            origin == null || !origin.isCurrent() -> false
            scanArgs.flow == HOMEPAGE && !origin.account.isSpendable ->
                error.replaceFromScan(
                    origin.entryId, origin.isCurrent, ErrorArgs.General(AccountOperationUnsupportedException.viewOnly())
                )
            scanArgs.flow == SEND -> {
                val owner = scanArgs.sendEntryId ?: return false
                navigationRouter.deliverFromVisit(origin.entryId, origin.isCurrent) {
                    prefillSend.request(owner, null, PrefillSendData.FromAddressScan(address))
                    NavigationCommand.Back
                }
            }
            else -> navigationRouter.deliverFromVisit(origin.entryId, origin.isCurrent) {
                NavigationCommand.Replace(listOf(Send(address, addressType.recipientType())))
            }
        }
    }

    private fun AddressType.recipientType() = when (this) {
        AddressType.Tex -> cash.z.ecc.sdk.model.AddressType.TEX
        AddressType.Transparent -> cash.z.ecc.sdk.model.AddressType.TRANSPARENT
        else -> cash.z.ecc.sdk.model.AddressType.UNIFIED
    }
}
