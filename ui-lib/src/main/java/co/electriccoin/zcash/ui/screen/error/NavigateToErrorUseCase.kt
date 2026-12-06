package co.electriccoin.zcash.ui.screen.error

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.SynchronizerError
import co.electriccoin.zcash.ui.common.repository.KeystoneFirmwareBelowMinimumException
import co.electriccoin.zcash.ui.common.model.isRetryableSyncFailure
import kotlinx.serialization.Serializable
import java.util.UUID

class NavigateToErrorUseCase(
    private val navigationRouter: NavigationRouter,
) {
    private val pending = linkedMapOf<ErrorRoute, ErrorArgs>()

    operator fun invoke(args: ErrorArgs, navigate: NavigationRouter.(Any) -> Unit = { forward(it) }) {
        navigationRouter.navigate(stage(args))
    }

    suspend fun replaceFrom(
        sourceEntryId: String,
        args: ErrorArgs,
        canDeliver: () -> Boolean,
    ): Boolean {
        var route: ErrorRoute? = null
        var committed = false
        return try {
            navigationRouter.commitFrom(sourceEntryId, canDeliver, onCommitted = { committed = true }) {
                val errorRoute = stage(args)
                route = errorRoute
                NavigationCommand.Replace(listOf(errorRoute))
            }
        } finally {
            if (!committed) route?.let(::clear)
        }
    }

    internal fun stage(args: ErrorArgs): ErrorRoute {
        val id = UUID.randomUUID().toString()
        val route = when (args) {
            is ErrorArgs.ShieldingError, is ErrorArgs.General, is ErrorArgs.ShieldingGeneralError,
            is ErrorArgs.SeedRecoveryFailed -> ErrorDialog(id)
            is ErrorArgs.SyncError -> {
                if (isSyncError(args.synchronizerError)) SyncErrorArgs(id) else ErrorBottomSheet(id)
            }
            is ErrorArgs.KeystoneFirmwareUpdateRequired, is ErrorArgs.KeystoneAccountUnsupported -> ErrorBottomSheet(id)
        }
        return rememberRoute(route, args)
    }

    internal fun stageSeedReset(args: ErrorArgs.SeedRecoveryFailed): SeedRecoveryResetArgs =
        rememberRoute(SeedRecoveryResetArgs(UUID.randomUUID().toString()), args)

    internal fun seedResetOwner(route: SeedRecoveryResetArgs): ErrorArgs.SeedRecoveryFailed? =
        argsFor(route) as? ErrorArgs.SeedRecoveryFailed

    internal fun leaveSeedReset(route: SeedRecoveryResetArgs): NavigationCommand {
        val args = seedResetOwner(route)
        clear(route)
        return if (args?.ownsWallet?.invoke() == true) {
            NavigationCommand.Replace(listOf(stage(args)))
        } else {
            NavigationCommand.Back
        }
    }

    private fun <R : ErrorRoute> rememberRoute(route: R, args: ErrorArgs): R {
        synchronized(pending) {
            if (pending.size >= MAX_PENDING_ERRORS) pending.remove(pending.keys.first())
            pending[route] = args
        }
        return route
    }

    internal fun isSyncError(synchronizerError: SynchronizerError): Boolean =
        synchronizerError.isRetryableSyncFailure()

    internal fun argsFor(route: ErrorRoute): ErrorArgs? = synchronized(pending) { pending[route] }

    internal fun clear(route: ErrorRoute) {
        synchronized(pending) { pending.remove(route) }
    }

    private companion object {
        const val MAX_PENDING_ERRORS = 16
    }
}

fun NavigateToErrorUseCase.showFrom(
    sourceEntryId: String?,
    args: ErrorArgs,
    replace: Boolean = false,
    isStillAllowed: () -> Boolean = { true },
) {
    if (!isStillAllowed()) return
    if (sourceEntryId == null) {
        invoke(args)
    } else {
        invoke(args) { route ->
            stageResultFrom(sourceEntryId, isStillAllowed) {
                if (replace) NavigationCommand.Replace(listOf(route)) else NavigationCommand.Forward(listOf(route))
            }
        }
    }
}

sealed interface ErrorRoute

@Serializable
internal data class SeedRecoveryResetArgs(val id: String) : ErrorRoute

sealed interface ErrorArgs {
    class SeedRecoveryFailed(internal val ownsWallet: () -> Boolean) : ErrorArgs

    data class SyncError(
        val synchronizerError: SynchronizerError,
        val failureEpisode: Any? = null,
    ) : ErrorArgs

    data class ShieldingError(
        val error: SubmitResult
    ) : ErrorArgs

    data class ShieldingGeneralError(
        val exception: Exception
    ) : ErrorArgs

    data class General(
        val exception: Exception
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
