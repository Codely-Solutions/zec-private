package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.awaitForegroundAfterAuthentication
import co.electriccoin.zcash.ui.isAtEntry
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProvider
import co.electriccoin.zcash.ui.common.provider.WalletActionAccess
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricRequest
import co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException
import co.electriccoin.zcash.ui.common.repository.BiometricsFailureException
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.util.FileShareUtil
import co.electriccoin.zcash.work.DeleteDiagnosticExportWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class ExportPrivateDataUseCase(
    private val context: Context,
    private val biometricRepository: BiometricRepository,
    private val walletActionAccess: WalletActionAccess,
    private val accountDataSource: AccountDataSource,
    private val navigationRouter: NavigationRouter,
    private val applicationStateProvider: ApplicationStateProvider,
) {
    private val export = Mutex()

    internal var scheduleCleanup: (File) -> Unit = {
        DeleteDiagnosticExportWorker.schedule(context, it).result.get()
    }

    suspend operator fun invoke(
        sourceEntryId: String? = null,
        sourceFile: suspend () -> File,
    ): Boolean {
        val owner = selectedSpendableAccount()
        val isForeground = { navigationRouter.isForegroundAtEntry(sourceEntryId) }
        if (owner == null || !isForeground() || !export.tryLock()) return false
        return try {
            val ownerPermit = walletActionAccess.capture(owner)
            val isAllowed = {
                navigationRouter.isAtEntry(sourceEntryId) && ownerPermit?.invoke() == true &&
                    selectedSpendableAccount()?.sdkAccount?.accountUuid == owner.sdkAccount.accountUuid
            }
            isForeground() && isAllowed() && run {
                biometricRepository.requestBiometrics(
                    BiometricRequest(
                        message = stringRes(
                            R.string.authentication_system_ui_subtitle,
                            stringRes(R.string.authentication_use_case_export_data)
                        )
                    )
                )
                val resumed = sourceEntryId == null || navigationRouter.awaitForegroundAfterAuthentication(
                    sourceEntryId, applicationStateProvider.isInForeground, walletActionAccess.changes, isAllowed
                )
                resumed && isAllowed() && shareApprovedExport(sourceFile, isAllowed, isForeground)
            }
        } catch (_: BiometricsFailureException) {
            false
        } catch (_: BiometricsCancelledException) {
            false
        } finally {
            export.unlock()
        }
    }

    private fun selectedSpendableAccount() = accountDataSource.allAccounts.value
        ?.firstOrNull { it.isSelected }
        ?.takeIf { it.isSpendable }

    private suspend fun shareApprovedExport(
        sourceFile: suspend () -> File,
        isAllowed: () -> Boolean,
        isChooserAllowed: () -> Boolean,
    ): Boolean {
        var staged: File? = null
        var shared = false
        try {
            val intent = withContext(Dispatchers.IO) {
                if (!isAllowed()) return@withContext null
                val source = sourceFile()
                if (!isAllowed()) return@withContext null
                val directory = File(context.cacheDir, DeleteDiagnosticExportWorker.DIRECTORY).apply { mkdirs() }
                val output = File(directory, "${UUID.randomUUID()}_${source.name}")
                staged = output
                scheduleCleanup(output)
                currentCoroutineContext().ensureActive()
                if (!isAllowed()) return@withContext null
                source.copyTo(output, overwrite = true)
                FileShareUtil.newShareContentIntent(
                    context = context,
                    file = output,
                    fileType = FileShareUtil.ZASHI_INTERNAL_DATA_MIME_TYPE,
                    sharePickerText = context.getString(R.string.export_data_export_data_chooser_title),
                    versionInfo = VersionInfo.new(context.applicationContext),
                )
            } ?: return false
            withContext(Dispatchers.Main.immediate) {
                currentCoroutineContext().ensureActive()
                if (isAllowed() && isChooserAllowed()) {
                    context.startActivity(intent)
                    shared = true
                }
            }
            return shared
        } finally {
            if (!shared) withContext(NonCancellable + Dispatchers.IO) { staged?.delete() }
        }
    }
}
