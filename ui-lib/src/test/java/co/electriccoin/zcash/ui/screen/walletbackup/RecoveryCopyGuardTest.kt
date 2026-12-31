package co.electriccoin.zcash.ui.screen.walletbackup

import co.electriccoin.zcash.ui.common.model.AppAccessSession
import kotlin.test.Test
import kotlin.test.assertEquals

class RecoveryCopyGuardTest {
    @Test
    fun hiddenStatePreservesTheGridWithoutAnyRecoveryWords() {
        val words = listOf("synthetic", "example", "only")
        assertEquals("* * *", recoveryText(words, false))
        assertEquals("synthetic example only", recoveryText(words, true))
    }

    @Test
    fun biometricPausePreservesOnlyThePromptAndDismissalRevokesIt() {
        val access = AppAccessSession().apply { unlock() }
        val reveal = BackupReveal(access.grant)
        val grant = checkNotNull(access.grant.value)
        val request = checkNotNull(reveal.begin())
        assertEquals(null, reveal.begin())
        reveal.hide()
        reveal.complete(request, grant)
        val previous = checkNotNull(reveal.display.value.owner)
        assertEquals(true, reveal.permits(grant, previous))
        reveal.hide()
        assertEquals(false, reveal.permits(grant, previous))

        val expired = checkNotNull(reveal.begin())
        reveal.dismiss()
        val fresh = checkNotNull(reveal.begin())
        reveal.complete(expired, grant)
        assertEquals(false, reveal.permits(grant))
        reveal.complete(fresh, grant)
        assertEquals(true, reveal.permits(grant))
        assertEquals(false, reveal.permits(grant, previous))
    }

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
        reveal.complete(checkNotNull(reveal.begin()), first)
        assertEquals(true, reveal.permits(first))
        access.lock()
        assertEquals(false, reveal.permits(first))
        access.unlock()
        val second = requireNotNull(access.grant.value)
        reveal.complete(checkNotNull(reveal.begin()), first)
        assertEquals(false, reveal.permits(second))
        reveal.complete(checkNotNull(reveal.begin()), second)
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
