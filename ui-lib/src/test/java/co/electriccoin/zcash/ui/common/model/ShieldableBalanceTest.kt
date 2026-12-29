package co.electriccoin.zcash.ui.common.model

import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import kotlin.test.Test
import kotlin.test.assertEquals

class ShieldableBalanceTest {
    @Test
    fun lockedFundsRemainVisibleButCannotEnableShielding() {
        val total = Zatoshi(SHIELDING_THRESHOLD_ZATOSHI + 2)
        val account = EditAccountFixtures.zodl().copy(transparentBalance = total, transparentLocked = Zatoshi(1))
        assertEquals(total, account.totalTransparentBalance)
        assertEquals(total - Zatoshi(1), account.shieldableBalance)
        assertEquals(true, account.isShieldingAvailable)
        for (locked in listOf(Zatoshi(2), total, total + Zatoshi(1), null)) {
            val changed = account.copy(transparentLocked = locked)
            assertEquals(false, changed.isShieldingAvailable)
            assertEquals(total, changed.totalTransparentBalance)
        }
    }
}
