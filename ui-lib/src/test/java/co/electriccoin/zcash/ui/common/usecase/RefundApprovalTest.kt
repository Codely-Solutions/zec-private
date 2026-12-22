package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationOrigin
import co.electriccoin.zcash.ui.NavigationOrigins
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.PaymentDraftOwner
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RefundApprovalTest {
    private var active: String? = "warning"
    private var valid = true
    private val owner = PaymentDraftOwner(mockk(), "form") { valid }
    private val sources = NavigationOrigins().apply {
        bindOrigin { active?.let { id -> NavigationOrigin(id) { active == id } } }
    }
    private val router = mockk<NavigationRouter> {
        every { origins } returns this@RefundApprovalTest.sources
    }

    @Test
    fun confirmationWaitsForOriginalFormToResume() = runTest {
        val result = async { owner.awaitReturn(router) }
        delay(1)
        active = null
        delay(100)
        assertFalse(result.isCompleted)
        active = "form"
        assertTrue(result.await())
    }

    @Test
    fun unrelatedFormDoesNotReceiveApproval() = runTest {
        active = "replacement"
        assertFalse(owner.awaitReturn(router))
    }

    @Test
    fun expiredApprovalCannotResume() = runTest {
        val result = async { owner.awaitReturn(router) }
        delay(1)
        valid = false
        active = "form"
        assertFalse(result.await())
    }
}
