package co.electriccoin.zcash.ui.screen.qrcode

import androidx.annotation.DrawableRes
import cash.z.ecc.android.sdk.model.WalletAddress
import co.electriccoin.zcash.ui.design.component.QrState
import co.electriccoin.zcash.ui.design.util.StringResource

sealed class QrCodeState {
    data object Loading : QrCodeState()

    data object Unavailable : QrCodeState()

    data class Prepared(
        val title: StringResource,
        val walletAddress: WalletAddress,
        val onAddressCopy: (String) -> Unit,
        val onQrCodeShare: (String) -> Unit,
        val receiverNotice: StringResource? = null,
    ) : QrCodeState() {
        fun toQrState(
            contentDescription: StringResource? = null,
            @DrawableRes centerImageResId: Int? = null
        ) = QrState(
            qrData = walletAddress.address,
            contentDescription = contentDescription,
            centerImage = centerImageResId
        )
    }
}
