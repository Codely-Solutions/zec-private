package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProvider
import co.electriccoin.zcash.ui.common.provider.WalletActionAccess
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf

internal fun testExportAuthorization() = mockk<WalletActionAccess> {
    coEvery { capture(any<WalletAccount>()) } returns { true }
    every { changes } returns flowOf(Unit)
}

internal fun testExportForeground() = mockk<ApplicationStateProvider> {
    every { isInForeground } returns flowOf(true)
}
