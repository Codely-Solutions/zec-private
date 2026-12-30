package co.electriccoin.zcash.ui.screen.more

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.integerResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.Spacer
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.common.ZodlInfoBottomSheetView

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReleaseHighlights(version: VersionInfo, close: () -> Unit, history: () -> Unit) {
    ZodlInfoBottomSheetView(
        onBack = close,
        primaryButton = ButtonState(
            text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_ok),
            onClick = close,
        ),
        secondaryButton = ButtonState(text = stringRes(R.string.private_release_history), onClick = history),
    ) {
        Text(
            text = stringResource(R.string.private_release_title, version.versionName.substringBefore(" (")),
            modifier = Modifier.semantics { heading() },
            style = ZashiTypography.textXl,
            color = ZashiColors.Text.textPrimary,
        )
        // Automated maintenance builds can have a new version without custom highlights.
        val entries = if (version.versionCode == integerResource(R.integer.private_highlights_code).toLong()) {
            stringArrayResource(R.array.private_release_highlights)
        } else {
            arrayOf(stringResource(R.string.private_release_fallback))
        }
        entries.forEach { entry ->
            Spacer(16.dp)
            Text(text = entry, style = ZashiTypography.textMd, color = ZashiColors.Text.textPrimary)
        }
    }
}
