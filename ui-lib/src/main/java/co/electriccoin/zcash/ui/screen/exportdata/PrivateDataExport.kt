package co.electriccoin.zcash.ui.screen.exportdata

import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.work.clearDiagnosticExports
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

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
    ): Boolean = wallet.write(token) {
        val allowed = { wallet.permits(token) && current() }
        var staged: File? = null
        var shared = false
        try {
            if (allowed()) {
                val file = withContext(Dispatchers.IO) {
                    val original = source()
                    check(directory.isDirectory || directory.mkdirs())
                    if (!allowed()) return@withContext null
                    clearDiagnosticExports(directory.toPath())
                    File(directory, "${UUID.randomUUID()}_${original.name}").also {
                        staged = it
                        schedule(it)
                        ensureActive()
                        if (!allowed()) return@withContext null
                        original.copyTo(it)
                    }
                }
                if (file != null) withContext(Dispatchers.Main.immediate) {
                    ensureActive()
                    val launch = prepare(file)
                    ensureActive()
                    if (allowed()) {
                        launch()
                        shared = true
                    }
                }
            }
            shared
        } finally {
            if (!shared) {
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatchingRecoverable { staged?.delete() }
                }
            }
        }
    } == true
}
