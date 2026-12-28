package co.electriccoin.zcash.ui.common.model

import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class WalletAccountPresentationTest {
    private val account = Account.new(AccountUuid.new(ByteArray(16) { it.toByte() }))

    @Test
    fun accountsSortDescendingAsZodlThenKeystoneThenLedger() {
        val zashi =
            ZodlAccount(
                sdkAccount = account,
                unifiedAddress = "u",
                transparentAddress = "t",
                saplingAddress = "s",
                orchardBalance = null,
                saplingBalance = null,
                ironwoodBalance = null,
                transparentBalance = null,
                isSelected = true,
            )
        val keystone =
            KeystoneAccount(
                sdkAccount = account,
                unifiedAddress = "u",
                transparentAddress = "t",
                orchardBalance = null,
                ironwoodBalance = null,
                transparentBalance = null,
                isSelected = false,
            )
        val ledger =
            LedgerAccount(
                sdkAccount = account,
                unifiedAddress = "u",
                transparentAddress = "t",
                orchardBalance = null,
                ironwoodBalance = null,
                transparentBalance = null,
                isSelected = false,
                deviceIdentity = null,
                zip32AccountIndex = Zip32AccountIndex.new(0L),
            )

        val sorted = listOf<WalletAccount>(ledger, keystone, zashi).sortedDescending()

        assertEquals(listOf(zashi, keystone, ledger), sorted)
    }

    @Test
    fun ledgerAccountToStringDoesNotLeakTheDeviceIdentity() {
        val ledger =
            LedgerAccount(
                sdkAccount = account,
                unifiedAddress = "u1secretaddress",
                transparentAddress = "t1secretaddress",
                orchardBalance = null,
                ironwoodBalance = null,
                transparentBalance = null,
                isSelected = false,
                deviceIdentity = "tpk0-deadbeef",
                zip32AccountIndex = Zip32AccountIndex.new(0L),
            )

        val printed = ledger.toString()

        assertFalse(printed.contains("tpk0-deadbeef"))
        assertFalse(printed.contains("u1secretaddress"))
        assertFalse(printed.contains("t1secretaddress"))
    }
}
