package co.electriccoin.zcash.ui.screen.walletbackup

import co.electriccoin.zcash.ui.common.model.AppAccessSession
import kotlin.test.Test
import kotlin.test.assertEquals

class RecoveryCopyGuardTest {
    @Test
    fun hiddenBirthdayNeverReadsPlaintext() {
        assertEquals("•••••••", birthdayText(false) { error("hidden") })
        assertEquals("1234567", birthdayText(true) { "1234567" })
        assertEquals("•••••••", birthdayText(false) { error("hidden again") })
    }

    @Test
    fun relockRejectsOldCopyAndLateBiometricSuccess() {
        val access = AppAccessSession()
        val reveal = BackupReveal(access.grant)
        access.unlock()
        val first = requireNotNull(access.grant.value)
        reveal.authorize(first)
        assertEquals(true, reveal.permits(first))
        access.lock()
        assertEquals(false, reveal.permits(first))
        access.unlock()
        val second = requireNotNull(access.grant.value)
        reveal.authorize(first)
        assertEquals(false, reveal.permits(second))
        reveal.authorize(second)
        assertEquals(false, reveal.permits(first))
        assertEquals(true, reveal.permits(second))
        reveal.hide()
        assertEquals(false, reveal.permits(second))
    }

    @Test
    fun callbackCapturedWhileRevealedChecksCurrentHiddenState() {
        var revealed = true
        var copies = 0
        val callback = {
            copyRecoveryIfRevealed(revealed, { error("hidden secret must not be evaluated") }, { copies++ })
        }
        revealed = false
        callback()
        assertEquals(0, copies)
    }

    @Test
    fun revealedCopyPassesExactText() {
        var copied = ""
        copyRecoveryIfRevealed(true, { "fake phrase only" }, { copied = it })
        assertEquals("fake phrase only", copied)
        copyRecoveryIfRevealed(true, { "1234567" }, { copied = it })
        assertEquals("1234567", copied)
    }
}
