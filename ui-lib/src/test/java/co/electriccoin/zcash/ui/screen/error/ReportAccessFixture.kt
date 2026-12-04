package co.electriccoin.zcash.ui.screen.error

import co.electriccoin.zcash.ui.common.usecase.WalletReportAccess
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf

internal fun noReportAccess() = mockk<WalletReportAccess> {
    every { bind(any(), any()) } returns { { false } }
    every { captureWalletOwner() } returns { false }
    every { grantChanges() } returns flowOf(Unit)
}
