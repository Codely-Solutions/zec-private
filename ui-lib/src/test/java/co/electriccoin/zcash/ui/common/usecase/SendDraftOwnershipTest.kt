package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class SendDraftOwnershipTest {
    private val access = AppAccessSession().apply { unlock() }
    private var revision = 1L
    private val selected = MutableStateFlow(listOf(EditAccountFixtures.zodl()))
    private val drafts = PrefillSendUseCase(
        mockk {
            every { allAccounts } returns selected
            every { selectionRevision } answers { revision }
        },
        access,
        WalletWriteAccess()
    )

    @Test
    fun abandonedRouteCannotSupplyANewScannedForm() = runTest {
        val first = PrefillSendData.FromAddressScan("first")
        val later = PrefillSendData.FromAddressScan("later")
        drafts.request(null, "declined", first)
        assertNull(withTimeoutOrNull(50) { drafts.observe("scanned", null).first() })
        drafts.request("scanned", null, later)
        assertEquals(later, drafts.observe("scanned", null).first().data)
        assertNull(withTimeoutOrNull(50) { drafts.observe("scanned", null).first() })
    }

    @Test
    fun replacementScanWinsOverInitialDraftAndIsConsumedOnce() = runTest {
        val scan = PrefillSendData.FromAddressScan("replacement")
        drafts.request(null, "new", PrefillSendData.FromAddressScan("initial"))
        drafts.request("owner", null, scan)
        assertNull(withTimeoutOrNull(50) { drafts.observe("different", null).first() })
        assertEquals(scan, drafts.observe("owner", "new").first().data)
        assertNull(withTimeoutOrNull(50) { drafts.observe("owner", "new").first() })
    }

    @Test
    fun changingAccountOrLockingRevokesDraftDuringValidation() = runTest {
        val data = PrefillSendData.FromAddressScan("address")
        drafts.request(null, "home", data)
        val pending = drafts.observe("form", "home").first()
        revision++
        assertFalse(pending.permits())
        drafts.request("form", null, data)
        val scan = drafts.observe("form", null).first()
        access.lock()
        access.unlock()
        assertFalse(scan.permits())
    }
}
