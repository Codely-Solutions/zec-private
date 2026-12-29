package co.electriccoin.zcash.ui.screen.exportdata

import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.work.clearDiagnosticExports
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** Keep reset and file creation serialized. Only a completed Android handoff may retain the copy. */
internal class PrivateDataExport(
    private val wallet: WalletWriteAccess,
    private val directory: File,
    private val schedule: (File) -> Unit,
) {
    suspend fun share(
        token: Long,
        current: () -> Boolean,
        source: suspend () -> File,
        prepare: (File) -> (() -> Unit),
    ): Boolean {
        val allowed = { wallet.permits(token) && current() }
        if (!allowed()) return false
        val original = wallet.write(token) {
            withContext(Dispatchers.IO) { if (allowed()) source() else null }
        } ?: return false
        val target = File(directory, "${UUID.randomUUID()}_${original.name}")
        // Let reset and other writes proceed while WorkManager acknowledges deletion.
        runInterruptible(Dispatchers.IO) { schedule(target) }
        return wallet.write(token) {
            copyAndShare(original, target, allowed, prepare)
        } == true
    }

    private suspend fun copyAndShare(
        original: File,
        target: File,
        allowed: () -> Boolean,
        prepare: (File) -> (() -> Unit),
    ): Boolean {
        var shared = false
        try {
            val copied = withContext(Dispatchers.IO) {
                ensureActive()
                if (!allowed()) return@withContext false
                check(directory.isDirectory || directory.mkdirs())
                clearDiagnosticExports(directory.toPath())
                original.copyTo(target)
                true
            }
            if (copied) withContext(Dispatchers.Main.immediate) {
                ensureActive()
                if (!allowed()) return@withContext
                val launch = prepare(target)
                ensureActive()
                if (allowed()) {
                    launch()
                    shared = true
                }
            }
            return shared
        } finally {
            if (!shared) {
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatchingRecoverable { target.delete() }
                }
            }
        }
    }
}
