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
import kotlin.test.assertTrue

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
        val delivered = drafts.observe("scanned", null).first()
        assertEquals(later, delivered.data)
        assertTrue(delivered.consume())
        assertFalse(delivered.consume())
        assertNull(withTimeoutOrNull(50) { drafts.observe("scanned", null).first() })
    }

    @Test
    fun replacementScanWinsOverInitialDraftAndIsConsumedOnce() = runTest {
        val scan = PrefillSendData.FromAddressScan("replacement")
        drafts.request(null, "new", PrefillSendData.FromAddressScan("initial"))
        drafts.request("owner", null, scan)
        assertNull(withTimeoutOrNull(50) { drafts.observe("different", null).first() })
        val delivered = drafts.observe("owner", "new").first()
        assertEquals(scan, delivered.data)
        assertTrue(delivered.consume())
        assertFalse(delivered.consume())
        assertNull(withTimeoutOrNull(50) { drafts.observe("owner", "new").first() })
    }

    @Test
    fun rotationKeepsOnlyTheLatestDraftOnTheOriginalForm() = runTest {
        val data = PrefillSendData.FromAddressScan("address")
        drafts.request(null, "token", data)
        val pending = drafts.observe("form", "token").first()
        assertNull(withTimeoutOrNull(50) { drafts.observe("other", "token").first() })
        assertTrue(drafts.observe("form", "token").first() === pending)
        drafts.request("form", null, PrefillSendData.FromAddressScan("replacement"))
        assertFalse(pending.consume())
        val replacement = drafts.observe("form", "token").first()
        drafts.clear()
        assertFalse(replacement.consume())
    }

    @Test
    fun changingAccountOrLockingRevokesDraftDuringValidation() = runTest {
        val data = PrefillSendData.FromAddressScan("address")
        drafts.request(null, "home", data)
        val pending = drafts.observe("form", "home").first()
        revision++
        assertFalse(pending.consume())
        assertTrue(pending.job.isCancelled)
        drafts.request("form", null, data)
        val scan = drafts.observe("form", null).first()
        access.lock()
        access.unlock()
        assertFalse(scan.consume())
        assertTrue(scan.job.isCancelled)
    }
}
