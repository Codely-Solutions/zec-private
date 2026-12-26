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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Suppress("TooManyFunctions")
class ErrorVM(
    args: ErrorArgs,
    private val navigationRouter: NavigationRouter,
    private val sendEmailUseCase: SendEmailUseCase,
    private val viewOnlyContent: ViewOnlyContent,
) : ViewModel() {
    val state: StateFlow<ErrorState> = MutableStateFlow(createState(args)).asStateFlow()

    private fun onBack() = navigationRouter.back()

    private fun createState(args: ErrorArgs): ErrorState =
        when (args) {
            is ErrorArgs.SyncError -> createSyncErrorState(args)
            is ErrorArgs.ShieldingError -> createShieldingErrorState(args)
            is ErrorArgs.General -> createGeneralErrorState(args)
            is ErrorArgs.ShieldingGeneralError -> createGeneralShieldingErrorState(args)
            is ErrorArgs.KeystoneFirmwareUpdateRequired -> createKeystoneFirmwareUpdateRequiredState(args)
            is ErrorArgs.KeystoneAccountUnsupported -> createKeystoneAccountUnsupportedState(args)
        }

    private fun createSyncErrorState(args: ErrorArgs.SyncError) =
        dialog(stringRes(R.string.smartBanner_help_syncError_title), stringRes(R.string.private_sync_error)) {
            sendReportClick(args)
        }

    private fun createKeystoneAccountUnsupportedState(args: ErrorArgs.KeystoneAccountUnsupported) =
        ErrorState(
            title = stringRes(R.string.error_keystone_account_title),
            message = stringRes(R.string.error_keystone_account_message),
            positive =
                ButtonState(
                    text = stringRes(R.string.error_keystone_firmware_close),
                    onClick = { navigationRouter.back() }
                ),
            negative =
                ButtonState(
                    text = stringRes(co.electriccoin.zcash.ui.design.R.string.send_report),
                    onClick = { sendReportClick(args.exception) }
                ),
            onBack = ::onBack,
        )

    private fun createKeystoneFirmwareUpdateRequiredState(args: ErrorArgs.KeystoneFirmwareUpdateRequired) =
        ErrorState(
            title = stringRes(R.string.error_keystone_firmware_title),
            message =
                args.exception.detected?.let { detected ->
                    stringRes(
                        R.string.error_keystone_firmware_message,
                        detected.toString(),
                        KeystoneFirmwareVersion.MINIMUM_SUPPORTED.toString()
                    )
                } ?: stringRes(
                    R.string.error_keystone_firmware_message_legacy,
                    KeystoneFirmwareVersion.MINIMUM_SUPPORTED.toString()
                ),
            positive =
                ButtonState(
                    text = stringRes(R.string.error_keystone_firmware_close),
                    onClick = { navigationRouter.back() }
                ),
            negative =
                ButtonState(
                    text = stringRes(co.electriccoin.zcash.ui.design.R.string.send_report),
                    onClick = { sendReportClick(args.exception) }
                ),
            onBack = ::onBack,
        )

    private fun createShieldingErrorState(args: ErrorArgs.ShieldingError) =
        dialog(
            stringRes(R.string.shieldFunds_error_title),
            stringRes(
                if (args.error is SubmitResult.Partial) R.string.private_shield_partial
                else R.string.shieldFunds_error_gprc_message
            )
        ) {
            sendReportClick(args)
        }

    private fun createGeneralErrorState(args: ErrorArgs.General): ErrorState {
        val exception = args.exception
        val unsupported = (exception as? AccountOperationUnsupportedException)?.kind?.errorCopy(viewOnlyContent)
        val message = when (exception) {
            is FreshShieldedAddressUnavailableException -> R.string.private_fresh_address_unavailable
            is UnsupportedZip321PaymentCountException -> R.string.private_single_payment_required
            else -> args.messageRes ?: R.string.error_general_message
        }
        return dialog(
            unsupported?.title ?: stringRes(R.string.error_general_title),
            unsupported?.message ?: stringRes(message)
        ) { sendReportClick(exception) }
    }

    private fun createGeneralShieldingErrorState(args: ErrorArgs.ShieldingGeneralError) =
        dialog(stringRes(R.string.shieldFunds_error_title), stringRes(R.string.shieldFunds_error_gprc_message)) {
            sendReportClick(args.exception, args.permitsReport)
        }

    private fun dialog(
        title: StringResource,
        message: StringResource,
        report: () -> Unit,
    ) = ErrorState(
        title = title,
        message = message,
        positive = ButtonState(
            text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_ok),
            onClick = ::onBack
        ),
        negative = ButtonState(
            text = stringRes(co.electriccoin.zcash.ui.design.R.string.send_report),
            onClick = report
        ),
        onBack = ::onBack,
    )

    private fun sendReportClick(args: ErrorArgs.ShieldingError) =
        viewModelScope.launch {
            withContext(NonCancellable) {
                if (!args.permitsReport()) return@withContext
                navigationRouter.back()
                when (args.error) {
                    is SubmitResult.Failure -> {
                        sendEmailUseCase(args.error)
                    }

                    is SubmitResult.GrpcFailure -> {
                        sendEmailUseCase(args.error)
                    }

                    is SubmitResult.Partial -> {
                        sendEmailUseCase(args.error, args.permitsReport)
                    }

                    is SubmitResult.Error -> {
                        sendEmailUseCase(args.error)
                    }

                    is SubmitResult.Success -> {
                        // do nothing
                    }
                }
            }
        }

    private fun sendReportClick(args: ErrorArgs.SyncError) =
        viewModelScope.launch {
            withContext(NonCancellable) {
                navigationRouter.back()
                sendEmailUseCase(args.synchronizerError)
            }
        }

    private fun sendReportClick(exception: Exception, permitsReport: () -> Boolean = { true }) =
        viewModelScope.launch {
            withContext(NonCancellable) {
                if (!permitsReport()) return@withContext
                navigationRouter.back()
                sendEmailUseCase(exception, permitsReport)
            }
        }
}
