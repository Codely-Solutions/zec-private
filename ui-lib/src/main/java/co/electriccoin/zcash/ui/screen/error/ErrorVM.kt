package co.electriccoin.zcash.ui.screen.error

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.AccountOperationUnsupportedException
import co.electriccoin.zcash.ui.common.model.KeystoneFirmwareVersion
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.errorCopy
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.common.datasource.FreshShieldedAddressUnavailableException
import co.electriccoin.zcash.ui.common.datasource.UnsupportedZip321PaymentCountException
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class ErrorVM(
    private val args: ErrorArgs,
    private val navigationRouter: NavigationRouter,
    private val sendEmailUseCase: SendEmailUseCase,
    private val viewOnlyContent: ViewOnlyContent,
) : ViewModel() {
    private var report: Job? = null

    internal fun endVisit() {
        report?.cancel()
    }

    internal fun state(entryId: String, visit: ScreenVisit?): ErrorState {
        val current = { visit?.isCurrent() == true }
        val close = {
            if (current()) {
                report?.cancel()
                navigationRouter.navigateFromVisit(entryId, current) { NavigationCommand.Back }
            }
        }
        val (title, message) = copyFor(args)
        val hardware = args is ErrorArgs.KeystoneFirmwareUpdateRequired || args is ErrorArgs.KeystoneAccountUnsupported
        val dismiss = if (hardware) R.string.error_keystone_firmware_close
            else co.electriccoin.zcash.ui.design.R.string.general_ok
        return ErrorState(
            title = title,
            message = message,
            positive = ButtonState(text = stringRes(dismiss), onClick = close),
            negative = ButtonState(text = stringRes(co.electriccoin.zcash.ui.design.R.string.send_report)) {
                if (current() && report?.isActive != true) {
                    report = viewModelScope.launch {
                        val sent = runCatchingRecoverable { share(args, current) }.getOrDefault(false)
                        if (sent) navigationRouter.navigateFromVisit(entryId, current) { NavigationCommand.Back }
                    }
                }
            },
            onBack = close,
        )
    }

    private fun copyFor(args: ErrorArgs): Pair<StringResource, StringResource> = when (args) {
        is ErrorArgs.SyncError ->
            stringRes(R.string.smartBanner_help_syncError_title) to stringRes(R.string.private_sync_error)
        is ErrorArgs.ShieldingError, is ErrorArgs.ShieldingGeneralError -> {
            val partial = args is ErrorArgs.ShieldingError && args.error is SubmitResult.Partial
            stringRes(R.string.shieldFunds_error_title) to stringRes(
                if (partial) R.string.private_shield_partial else R.string.shieldFunds_error_gprc_message
            )
        }
        is ErrorArgs.KeystoneAccountUnsupported ->
            stringRes(R.string.error_keystone_account_title) to stringRes(R.string.error_keystone_account_message)
        is ErrorArgs.KeystoneFirmwareUpdateRequired -> {
            val message = args.exception.detected?.let {
                stringRes(
                    R.string.error_keystone_firmware_message,
                    it.toString(),
                    KeystoneFirmwareVersion.MINIMUM_SUPPORTED.toString()
                )
            } ?: stringRes(
                R.string.error_keystone_firmware_message_legacy,
                KeystoneFirmwareVersion.MINIMUM_SUPPORTED.toString()
            )
            stringRes(R.string.error_keystone_firmware_title) to message
        }
        is ErrorArgs.General -> generalCopy(args)
    }

    private fun generalCopy(args: ErrorArgs.General): Pair<StringResource, StringResource> {
        val exception = args.exception
        val unsupported = (exception as? AccountOperationUnsupportedException)?.kind?.errorCopy(viewOnlyContent)
        val message = when (exception) {
            is FreshShieldedAddressUnavailableException -> R.string.private_fresh_address_unavailable
            is UnsupportedZip321PaymentCountException -> R.string.private_single_payment_required
            else -> args.messageRes ?: R.string.error_general_message
        }
        return (unsupported?.title ?: stringRes(R.string.error_general_title)) to
            (unsupported?.message ?: stringRes(message))
    }

    private suspend fun share(args: ErrorArgs, current: () -> Boolean): Boolean = when (args) {
        is ErrorArgs.General -> sendEmailUseCase(args.exception, current)
        is ErrorArgs.SyncError -> sendEmailUseCase(args.synchronizerError, current)
        is ErrorArgs.KeystoneAccountUnsupported -> sendEmailUseCase(args.exception, current)
        is ErrorArgs.KeystoneFirmwareUpdateRequired -> sendEmailUseCase(args.exception, current)
        is ErrorArgs.ShieldingGeneralError -> sendEmailUseCase(args.exception) { current() && args.permitsReport() }
        is ErrorArgs.ShieldingError -> shareShielding(args, current)
    }

    private suspend fun shareShielding(args: ErrorArgs.ShieldingError, current: () -> Boolean): Boolean {
        val allowed = { current() && args.permitsReport() }
        if (!allowed()) return false
        return when (val result = args.error) {
            is SubmitResult.Failure -> sendEmailUseCase(result)
            is SubmitResult.GrpcFailure -> sendEmailUseCase(result)
            is SubmitResult.Partial -> sendEmailUseCase(result, allowed)
            is SubmitResult.Error -> sendEmailUseCase(result)
            is SubmitResult.Success -> false
        }
    }
}
