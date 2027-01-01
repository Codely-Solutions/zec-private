package co.electriccoin.zcash.ui.common.usecase

import androidx.annotation.DrawableRes
import cash.z.ecc.android.sdk.MigrationPausedUntilNetworkUpgradeException
import cash.z.ecc.android.sdk.MigrationWalletTipUnavailableException
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.component.error
import co.electriccoin.zcash.ui.common.model.AccountOperationUnsupportedException
import co.electriccoin.zcash.ui.common.model.LceContent
import co.electriccoin.zcash.ui.common.model.LceError
import co.electriccoin.zcash.ui.common.model.errorCopy
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.component.ZashiConfirmationState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes

/**
 * A scheduled migration was asked for before the NU7 activation. The SDK refuses it, and the
 * generic failure copy would hide why, so it gets its own message.
 */
fun Throwable?.isMigrationPausedUntilNetworkUpgrade(): Boolean =
    generateSequence(this) { it.cause }.any { it is MigrationPausedUntilNetworkUpgradeException }

/**
 * A scheduled migration was asked for while the wallet has no chain tip yet, so whether NU7 has activated is not known.
 * Syncing fixes it, and the pause copy would be the wrong reason once the upgrade has happened.
 */
fun Throwable?.isMigrationWalletTipUnavailable(): Boolean =
    generateSequence(this) { it.cause }.any { it is MigrationWalletTipUnavailableException }

class ErrorMapperUseCase(
    private val sendEmail: SendEmailUseCase,
    private val viewOnlyContent: ViewOnlyContent,
) {
    /**
     * An [AccountOperationUnsupportedException] carries its own copy and overrides whatever title
     * and message the call site passed — the caller cannot know a Ledger or view-only account was
     * selected, and the generic failure copy would be misleading.
     *
     * The defaults draw retry above contact support; a screen whose design puts contact support
     * first passes [isSupportFirst] together with its own [primaryStyle], [secondaryStyle] and
     * [icon].
     */
    fun mapToState(
        error: LceContent.Error,
        title: StringResource? = null,
        message: StringResource? = null,
        primaryText: StringResource = stringRes(co.electriccoin.zcash.ui.design.R.string.disconnectHWWallet_tryAgain),
        primaryStyle: ButtonStyle? = null,
        secondaryStyle: ButtonStyle? = null,
        isSupportFirst: Boolean = false,
        @DrawableRes icon: Int? = null,
        recoveryAccess: (() -> Boolean)? = null,
    ): LceError.BottomSheet {
        val unsupported = (error.cause as? AccountOperationUnsupportedException)?.kind?.errorCopy(viewOnlyContent)
        val isMigrationPaused = error.cause.isMigrationPausedUntilNetworkUpgrade()
        val isMigrationTipUnavailable = error.cause.isMigrationWalletTipUnavailable()
        return mapToBottomSheet(
            error = error,
            title =
                when {
                    unsupported != null -> {
                        unsupported.title
                    }

                    isMigrationPaused -> {
                        stringRes(co.electriccoin.zcash.ui.design.R.string.migrationUpgradePaused_title)
                    }

                    isMigrationTipUnavailable -> {
                        stringRes(co.electriccoin.zcash.ui.design.R.string.migrationTipUnavailable_title)
                    }

                    else -> {
                        title ?: stringRes(co.electriccoin.zcash.ui.design.R.string.private_generic_error_title)
                    }
                },
            message =
                when {
                    unsupported != null -> {
                        unsupported.message
                    }

                    isMigrationPaused -> {
                        stringRes(co.electriccoin.zcash.ui.design.R.string.migrationUpgradePaused_message)
                    }

                    isMigrationTipUnavailable -> {
                        stringRes(co.electriccoin.zcash.ui.design.R.string.migrationTipUnavailable_message)
                    }

                    else -> {
                        message
                            ?: stringRes(co.electriccoin.zcash.ui.design.R.string.swapAndPay_failure_laterDesc)
                    }
                },
            primaryText = primaryText,
            primaryStyle = primaryStyle,
            secondaryStyle = secondaryStyle,
            isSupportFirst = isSupportFirst,
            icon = icon,
            recoveryAccess = recoveryAccess,
        )
    }

    private fun mapToBottomSheet(
        error: LceContent.Error,
        title: StringResource,
        message: StringResource,
        primaryText: StringResource,
        primaryStyle: ButtonStyle?,
        secondaryStyle: ButtonStyle?,
        isSupportFirst: Boolean,
        @DrawableRes icon: Int?,
        recoveryAccess: (() -> Boolean)?,
    ) = LceError.BottomSheet(
        share = { current ->
            recoveryAccess == null && sendEmail(error.cause as? Exception ?: Exception(error.cause), current)
        }
    ) { support, cancel ->
        val local = recoveryAccess != null
        ZashiConfirmationState.error(
            title = title,
            message = message,
            primaryText = primaryText,
            primaryStyle = primaryStyle ?: if (local) ButtonStyle.PRIMARY else ButtonStyle.TERTIARY,
            secondaryStyle = secondaryStyle ?: if (local) ButtonStyle.TERTIARY else ButtonStyle.PRIMARY,
            secondaryText = stringRes(
                if (local) {
                    co.electriccoin.zcash.ui.design.R.string.general_close
                } else {
                    co.electriccoin.zcash.ui.design.R.string.disconnectHWWallet_contactSupport
                }
            ),
            isSecondaryFirst = isSupportFirst,
            icon = icon ?: R.drawable.ic_reset_zashi_warning,
            onPrimary = {
                cancel()
                if (recoveryAccess?.invoke() != false) error.restart()
            },
            onBack = {
                cancel()
                error.dismiss()
            },
            onSecondary = if (recoveryAccess == null) support else {
                { if (recoveryAccess()) error.dismiss() }
            },
        )
    }
}
