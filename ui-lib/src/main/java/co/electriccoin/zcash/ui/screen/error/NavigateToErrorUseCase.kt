package co.electriccoin.zcash.ui.screen.error

import co.electriccoin.lightwallet.client.model.ResponseException
import co.electriccoin.lightwallet.client.model.UninitializedTorClientException
import co.electriccoin.zcash.ui.queueFromVisit
import kotlinx.coroutines.CoroutineScope
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.deliverAccountResult
import co.electriccoin.zcash.ui.deliverFromVisit
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.SynchronizerError
import co.electriccoin.zcash.ui.common.repository.HomeMessageData
import co.electriccoin.zcash.ui.common.repository.KeystoneFirmwareBelowMinimumException
import co.electriccoin.zcash.ui.design.util.getCausesAsSequence

class NavigateToErrorUseCase(
    private val navigationRouter: NavigationRouter,
) {
    private data class Pending(val route: Any, val args: ErrorArgs)
    private val pending = AtomicReference<Pending?>()

    // The back stack contains only an opaque token. Delivered errors live in the entry's ViewModel.
    private fun routeFor(args: ErrorArgs): Any {
        val token = UUID.randomUUID().toString()
        val route = when (args) {
            is ErrorArgs.General, is ErrorArgs.ShieldingError, is ErrorArgs.ShieldingGeneralError -> ErrorDialog(token)
            is ErrorArgs.SyncError -> if (isSyncError(args.synchronizerError)) SyncErrorArgs(token)
                else ErrorBottomSheet(token)
            is ErrorArgs.KeystoneFirmwareUpdateRequired, is ErrorArgs.KeystoneAccountUnsupported ->
                ErrorBottomSheet(token)
        }
        pending.set(Pending(route, args))
        return route
    }

    internal fun take(route: Any): ErrorArgs? {
        val expected = pending.get()?.takeIf { it.route == route } ?: return null
        return expected.args.takeIf { pending.compareAndSet(expected, null) }
    }

    operator fun invoke(args: ErrorArgs, navigate: NavigationRouter.(Any) -> Unit = { forward(it) }) {
        navigationRouter.navigate(routeFor(args))
    }

    suspend fun removalFailed(entryId: String, failure: ErrorArgs.General) {
        val visits = navigationRouter.origins?.enrollmentVisits ?: return invoke(failure)
        navigationRouter.deliverAccountResult(entryId, visits) {
            // Create the single-use token only after the removal screen resumes.
            NavigationCommand.Forward(listOf(routeFor(failure)))
        }
    }

    fun navigateToSyncError(message: HomeMessageData.Error): Boolean {
        if (!isSyncError(message.synchronizerError)) return false
        navigationRouter.forward(routeFor(ErrorArgs.SyncError(message.synchronizerError)))
        return true
    }

    @Suppress("MagicNumber")
    private fun isSyncError(synchronizerError: SynchronizerError): Boolean =
        synchronizerError.cause
            ?.getCausesAsSequence()
            .orEmpty()
            .any { e ->
                when {
                    e is ResponseException && e.code in 500..599 -> true

                    e is ResponseException &&
                        e.code == 3200 &&
                        (500..599)
                            .any { e.message.orEmpty().contains("$it", true) }
                    -> true

                    e is ResponseException &&
                        e.code == 3200 &&
                        e.message.orEmpty().contains("Tonic error: transport error", true)
                    -> true

                    e is UninitializedTorClientException -> true

                    else -> false
                }
            }

    fun queueFromVisit(scope: CoroutineScope, entryId: String, permits: () -> Boolean, failure: ErrorArgs.General) {
        navigationRouter.queueFromVisit(scope, entryId, permits) {
            NavigationCommand.Forward(listOf(routeFor(failure)))
        }
    }

    internal fun showFromVisit(entryId: String, permits: () -> Boolean, failure: ErrorArgs.General) {
        navigationRouter.navigateFromVisit(entryId, permits) {
            NavigationCommand.Forward(listOf(routeFor(failure)))
        }
    }

    suspend fun replaceFromScan(entryId: String, permits: () -> Boolean, failure: ErrorArgs.General) =
        navigationRouter.deliverFromVisit(entryId, permits) {
            NavigationCommand.Replace(listOf(routeFor(failure)))
        }

    internal fun replaceFirmwareFromScan(
        entryId: String,
        permits: () -> Boolean,
        error: KeystoneFirmwareBelowMinimumException,
    ) {
        navigationRouter.navigateFromVisit(entryId, permits) {
            NavigationCommand.Replace(listOf(routeFor(ErrorArgs.KeystoneFirmwareUpdateRequired(error))))
        }
    }

    internal suspend fun deliverFromScan(entryId: String, permits: () -> Boolean, failure: ErrorArgs.General) =
        navigationRouter.deliverFromVisit(entryId, permits) {
            NavigationCommand.Forward(listOf(routeFor(failure)))
        }
}

sealed interface ErrorArgs {
    data class SyncError(
        val synchronizerError: SynchronizerError
    ) : ErrorArgs

    data class ShieldingError(
        val error: SubmitResult,
        val permitsReport: () -> Boolean,
    ) : ErrorArgs

    data class ShieldingGeneralError(
        val exception: Exception,
        val permitsReport: () -> Boolean,
    ) : ErrorArgs

    data class General(
        val exception: Exception,
        @androidx.annotation.StringRes val messageRes: Int? = null,
    ) : ErrorArgs

    /**
     * The scanned Keystone-signed PCZT came from firmware below the minimum supported version
     * (MOB-1510). The exception's `detected` is `null` when the firmware is too old to stamp its
     * version at all.
     */
    data class KeystoneFirmwareUpdateRequired(
        val exception: KeystoneFirmwareBelowMinimumException
    ) : ErrorArgs

    /**
     * A scanned Keystone account can't be used by this app — typically its UFVK belongs to a
     * different network than the app is built for (e.g. a mainnet Keystone account scanned into a
     * testnet build), which surfaces as a derivation failure.
     */
    data class KeystoneAccountUnsupported(
        val exception: Exception
    ) : ErrorArgs
}
