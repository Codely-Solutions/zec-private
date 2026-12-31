package co.electriccoin.zcash.ui.common.usecase

import androidx.compose.ui.graphics.Color
import cash.z.ecc.android.sdk.model.Account
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.EnrollmentReturn
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccountAlreadyExistsException
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccountImportException
import co.electriccoin.zcash.ui.common.model.ViewOnlyPendingImportMissingException
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.PendingViewOnlyImport
import co.electriccoin.zcash.ui.common.repository.ViewOnlyPendingImportRepository
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenArgs
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenFlow
import co.electriccoin.zcash.ui.screen.viewingkey.alreadyimported.AlreadyImportedVKArgs
import co.electriccoin.zcash.ui.screen.viewingkey.alreadyimported.SelectionFailedVKArgs
import co.electriccoin.zcash.ui.screen.viewingkey.imported.ImportedVKArgs
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

/**
 * Serialize imports. After SDK success retire only that request, even if selection fails.
 * Finish the restart on cancellation but navigate only for the original, still active flow.
 */
internal class ImportViewOnlyAccountUseCase(
    private val pendingImportRepository: ViewOnlyPendingImportRepository,
    private val accountDataSource: AccountDataSource,
    private val synchronizerProvider: SynchronizerProvider,
    private val navigationRouter: NavigationRouter,
    private val metadataRepository: MetadataRepository,
) {
    private val mutex = Mutex()

    /**
     * @throws ViewOnlyPendingImportMissingException if the pending import is gone, typically after
     *         process death.
     * @throws ViewOnlyAccountImportException if the SDK rejected the key.
     */
    suspend operator fun invoke() {
        invoke(pendingImportRepository.get() ?: throw ViewOnlyPendingImportMissingException())
    }

    suspend operator fun invoke(requested: PendingViewOnlyImport) {
        val result = EnrollmentReturn(navigationRouter)
        val (requestId, route) = mutex.withLock {
            val snapshot = pendingImportRepository.snapshot()
            if (snapshot.value !== requested || !result.isCurrent()) return
            val route = withContext(NonCancellable) { importAndSelect(requested, snapshot.id) } ?: return
            snapshot.id to route
        }
        currentCoroutineContext().ensureActive()
        result.show(route, replace = false) {
            val current = pendingImportRepository.snapshot()
            current.id == requestId && current.value == null
        }
    }

    /**
     * Imports and selects the account, forgets the key and restarts the synchronizer, and returns
     * where the flow goes next.
     */
    private suspend fun importAndSelect(
        pending: PendingViewOnlyImport,
        requestId: String,
    ): Any? {
        val created =
            try {
                accountDataSource.importViewOnlyAccount(
                    ufvk = pending.ufvk,
                    name = pending.name,
                    birthday = pending.birthday,
                )
            } catch (_: ViewOnlyAccountAlreadyExistsException) {
                return AlreadyImportedVKArgs.takeIf { pendingImportRepository.replace(pending, null) }
            }
        return try {
            if (pendingImportRepository.replace(pending, null)) {
                selectImportedAccount(created, pending, requestId)
            } else {
                null
            }
        } finally {
            synchronizerProvider.resetSynchronizer()
        }
    }

    private suspend fun selectImportedAccount(
        created: Account,
        pending: PendingViewOnlyImport,
        requestId: String,
    ): Any {
        val selected = try {
            accountDataSource.selectImportedAccount(created) {
                val current = pendingImportRepository.snapshot()
                current.id == requestId && current.value == null
            }
        } catch (_: IOException) {
            // The account exists, but the selected account may change on restart.
            false
        }
        val current = pendingImportRepository.snapshot()
        if (current.id == requestId && current.value == null) {
            pending.color?.let { storeColor(created, it) }
        }
        if (!selected) return SelectionFailedVKArgs
        return if (pending.birthday != null) KeepOpenArgs(KeepOpenFlow.VIEW_ONLY) else ImportedVKArgs
    }

    /**
     * Stores [color] for [created] once the wallet lists it. The wait and the write together get at
     * most [COLOR_BUDGET], so a stuck store never holds back the synchronizer restart; running out of
     * it is only logged.
     */
    private suspend fun storeColor(
        created: Account,
        color: Color,
    ) {
        withTimeoutOrNull(COLOR_BUDGET) {
            val account =
                accountDataSource.allAccounts
                    .mapNotNull { accounts ->
                        accounts?.firstOrNull { it.sdkAccount.accountUuid == created.accountUuid }
                    }.first()
            metadataRepository.setAccountColor(account, color)
        } ?: Twig.warn { "View-only import: the account colour was not stored within $COLOR_BUDGET" }
    }

    private companion object {
        /**
         * The colour is cosmetic and the user waits behind it, so the whole step keeps the cap the
         * wait alone had; the account normally lists at once and the write is one small file.
         */
        val COLOR_BUDGET = 5.seconds
    }
}
