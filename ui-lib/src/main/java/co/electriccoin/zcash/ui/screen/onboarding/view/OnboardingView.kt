@file:Suppress("TooManyFunctions")

package co.electriccoin.zcash.ui.screen.onboarding.view

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.repository.WalletInitializationState
import co.electriccoin.zcash.ui.design.MINIMAL_WEIGHT
import co.electriccoin.zcash.ui.design.component.ZashiButton
import co.electriccoin.zcash.ui.design.component.ZashiButtonDefaults
import co.electriccoin.zcash.ui.design.newcomponent.PreviewScreens
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.dimensions.ZashiDimensions
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography

// TODO [#1001]: Screens in landscape mode
// TODO [#1001]: https://github.com/Electric-Coin-Company/zashi-android/issues/1001
@PreviewScreens
@Composable
private fun OnboardingComposablePreview() {
    ZcashTheme {
        Onboarding(
            onImportWallet = {},
            onCreateWallet = {},
            onContinueWallet = {},
            onRetrySetup = {}
        )
    }
}

/**
 * @param onImportWallet Callback when the user decides to import an existing wallet.
 * @param onCreateWallet Callback when the user decides to create a new wallet.
 */
@Composable
fun Onboarding(
    onImportWallet: () -> Unit,
    onCreateWallet: () -> Unit,
    onContinueWallet: () -> Unit,
    onRetrySetup: () -> Unit,
    initialization: WalletInitializationState = WalletInitializationState.IDLE,
    actionsEnabled: Boolean = true,
) {
    Scaffold { paddingValues ->
        Box(
            modifier =
                Modifier.background(
                    if (isSystemInDarkTheme()) {
                        @Suppress("MagicNumber") // does not make sense to suppress this
                        Brush.verticalGradient(
                            .0f to ZashiColors.Surfaces.bgSecondary,
                            .5f to ZashiColors.Surfaces.bgTertiary,
                            0.75f to ZashiColors.Surfaces.bgPrimary,
                        )
                    } else {
                        @Suppress("MagicNumber") // does not make sense to suppress this
                        Brush.verticalGradient(
                            .0f to ZashiColors.Surfaces.bgSecondary,
                            .5f to ZashiColors.Surfaces.bgTertiary,
                            0.75f to ZashiColors.Surfaces.bgPrimary,
                        )
                    }
                )
        ) {
            OnboardingMainContent(
                initialization = initialization,
                actionsEnabled = actionsEnabled,
                onImportWallet = onImportWallet,
                onCreateWallet = onCreateWallet,
                onContinueWallet = onContinueWallet,
                onRetrySetup = onRetrySetup,
                modifier =
                    Modifier
                        .padding(
                            top = paddingValues.calculateTopPadding() + ZashiDimensions.Spacing.spacing2xl,
                            bottom = paddingValues.calculateBottomPadding() + ZashiDimensions.Spacing.spacing4xl,
                            start = ZashiDimensions.Spacing.spacing3xl,
                            end = ZashiDimensions.Spacing.spacing3xl
                        )
            )
        }
    }
}

@Composable
private fun OnboardingMainContent(
    onImportWallet: () -> Unit,
    onCreateWallet: () -> Unit,
    onContinueWallet: () -> Unit,
    onRetrySetup: () -> Unit,
    initialization: WalletInitializationState,
    actionsEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .then(modifier),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.weight(1f))

        Image(
            modifier = Modifier.size(203.dp, 164.dp),
            painter = painterResource(id = co.electriccoin.zcash.ui.design.R.drawable.app_logo),
            contentDescription = stringResource(R.string.zcash_logo_content_description),
        )

        Spacer(modifier = Modifier.height(ZashiDimensions.Spacing.spacing5xl))

        Text(
            text = stringResource(R.string.plainOnboarding_title),
            style = ZashiTypography.textXl,
            textAlign = TextAlign.Center,
            color = ZashiColors.Text.textSecondary
        )

        @Suppress("MagicNumber") // does not make sense to suppress this
        Spacer(Modifier.weight(.75f))

        Spacer(modifier = Modifier.height(ZcashTheme.dimens.spacingDefault))

        Spacer(
            modifier =
                Modifier
                    .fillMaxHeight()
                    .weight(MINIMAL_WEIGHT)
        )

        val message = when (initialization) {
            WalletInitializationState.FAILED -> R.string.wallet_initialization_failed
            WalletInitializationState.INCOMPLETE -> R.string.wallet_initialization_incomplete
            else -> null
        }
        if (message != null) {
            Text(
                text = stringResource(message),
                style = ZashiTypography.textSm,
                color = ZashiColors.Text.textSecondary,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(ZashiDimensions.Spacing.spacingMd))
        }

        if (initialization == WalletInitializationState.IDLE) {
            ZashiButton(
                modifier = Modifier.fillMaxWidth().testTag(OnboardingTags.RESTORE_EXISTING_WALLET),
                text = stringResource(R.string.plainOnboarding_button_restoreWallet),
                onClick = onImportWallet,
                enabled = actionsEnabled,
                colors = ZashiButtonDefaults.tertiaryColors()
            )
            Spacer(modifier = Modifier.height(ZashiDimensions.Spacing.spacingMd))
        }

        OnboardingPrimaryAction(
            initialization = initialization,
            actionsEnabled = actionsEnabled,
            onCreateWallet = onCreateWallet,
            onContinueWallet = onContinueWallet,
            onRetrySetup = onRetrySetup
        )
    }
}

@Composable
private fun OnboardingPrimaryAction(
    initialization: WalletInitializationState,
    actionsEnabled: Boolean,
    onCreateWallet: () -> Unit,
    onContinueWallet: () -> Unit,
    onRetrySetup: () -> Unit,
) {
    val isWorking = initialization == WalletInitializationState.CHECKING ||
        initialization == WalletInitializationState.RUNNING
    val modifier = Modifier.fillMaxWidth()
    ZashiButton(
        onClick = when (initialization) {
            WalletInitializationState.INCOMPLETE -> onContinueWallet
            WalletInitializationState.FAILED -> onRetrySetup
            else -> onCreateWallet
        },
        enabled = actionsEnabled && !isWorking,
        isLoading = isWorking,
        text = stringResource(
            when (initialization) {
                WalletInitializationState.CHECKING -> R.string.wallet_initialization_checking
                WalletInitializationState.RUNNING -> R.string.wallet_initialization_running
                WalletInitializationState.INCOMPLETE -> R.string.wallet_initialization_continue
                WalletInitializationState.FAILED -> R.string.wallet_initialization_retry
                WalletInitializationState.IDLE -> R.string.plainOnboarding_button_createNewWallet
            }
        ),
        modifier = when (initialization) {
            WalletInitializationState.IDLE -> modifier.testTag(OnboardingTags.CREATE_NEW_WALLET)
            WalletInitializationState.INCOMPLETE -> modifier.testTag(OnboardingTags.CONTINUE_WALLET_SETUP)
            else -> modifier
        },
        hapticFeedbackType = HapticFeedbackType.Confirm
    )
}
