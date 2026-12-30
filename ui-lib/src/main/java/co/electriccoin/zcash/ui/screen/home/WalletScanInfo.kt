package co.electriccoin.zcash.ui.screen.home

import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cash.z.ecc.android.sdk.Synchronizer
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.rememberScreenVisit
import co.electriccoin.zcash.ui.screen.advancedsettings.AdvancedSettingsArgs
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.WalletSnapshotDataSource
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.model.WalletSnapshot
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.Spacer
import co.electriccoin.zcash.ui.design.component.ZashiBulletText
import co.electriccoin.zcash.ui.design.component.ZashiInfoText
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.common.ZodlInfoBottomSheetView
import org.koin.compose.koinInject

@Composable
internal fun WalletScanInfo(entry: NavBackStackEntry, connectionHelp: Boolean = false) {
    val snapshots = koinInject<WalletSnapshotDataSource>()
    val router = koinInject<NavigationRouter>()
    val snapshot by snapshots.current.collectAsStateWithLifecycle(initialValue = null)
    val visit = rememberScreenVisit(entry)
    WalletScanSheet(
        snapshot = snapshot,
        connectionHelp = connectionHelp,
        onSettings = {
            router.navigateFromVisit(
                entry.id,
                { visit?.isCurrent() == true && snapshot.needsSettings(connectionHelp) },
            ) {
                NavigationCommand.Replace(listOf(AdvancedSettingsArgs))
            }
        },
        onBack = router::back,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WalletScanSheet(
    snapshot: WalletSnapshot?,
    onSettings: () -> Unit,
    connectionHelp: Boolean = false,
    onBack: () -> Unit,
) {
    val info = scanInfo(snapshot)
    ZodlInfoBottomSheetView(
        onBack = onBack,
        secondaryButton = if (snapshot.needsSettings(connectionHelp)) {
            ButtonState(text = stringRes(R.string.settings_advanced), onClick = onSettings)
        } else {
            null
        },
        primaryButton =
            ButtonState(
                text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_ok),
                onClick = onBack,
            ),
    ) {
        if (info == ScanInfo.OFFLINE) {
            Image(painterResource(R.drawable.ic_info_wallet_disconnected), contentDescription = null)
            Spacer(12.dp)
        }
        Text(
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            text = stringResource(info.title),
            color = ZashiColors.Text.textPrimary,
            style = ZashiTypography.textXl,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(12.dp)
        Text(
            text = stringResource(
                if (info == ScanInfo.WAITING && snapshot.needsSettings(connectionHelp)) R.string.private_scan_advice
                else info.body
            ),
            color = ZashiColors.Text.textTertiary,
            style = ZashiTypography.textMd,
        )
        val gap = snapshot?.blocksRemaining ?: -1L
        if (gap > 0 && info.isScanning && LocalBalancesAvailable.current) {
            Spacer(12.dp)
            Text(
                text = stringResource(R.string.private_scan_gap, gap),
                color = ZashiColors.Text.textPrimary,
                style = ZashiTypography.textMd,
            )
        }
        if (info == ScanInfo.RESTORE) {
            Spacer(12.dp)
            ZashiBulletText(
                stringResource(R.string.home_info_restoring_bullet_1),
                stringResource(R.string.home_info_restoring_bullet_2),
                color = ZashiColors.Text.textTertiary,
            )
            if (LocalBalancesAvailable.current && snapshot?.isSpendable == false) {
                Spacer(32.dp)
                ZashiInfoText(stringResource(R.string.smartBanner_help_restore_warning))
            }
        }
    }
}

private fun WalletSnapshot?.needsSettings(connectionHelp: Boolean): Boolean =
    when (scanInfo(this)) {
        ScanInfo.OFFLINE -> true
        // Home can retain a stale height while the replacement engine has no snapshot.
        ScanInfo.WAITING -> connectionHelp && this?.isChainTipFresh != true
        else -> false
    }

internal enum class ScanInfo(@param:StringRes val title: Int, @param:StringRes val body: Int) {
    WAITING(R.string.private_scan_waiting, R.string.private_scan_waiting_info),
    OFFLINE(R.string.smartBanner_content_disconnected_title, R.string.smartBanner_help_diconnected_info),
    ERROR(R.string.smartBanner_help_syncError_title, R.string.private_sync_error),
    COMPLETE(R.string.private_scan_complete, R.string.private_scan_complete_info),
    RESTORE(R.string.smartBanner_help_restore_title, R.string.smartBanner_help_restore_info),
    RESCAN(R.string.smartBanner_help_resync_title, R.string.home_info_resyncing_message),
    SYNC(R.string.smartBanner_help_sync_title, R.string.smartBanner_help_sync_info),
}

private val ScanInfo.isScanning: Boolean
    get() = this == ScanInfo.RESTORE || this == ScanInfo.RESCAN || this == ScanInfo.SYNC

internal fun scanInfo(snapshot: WalletSnapshot?): ScanInfo =
    when {
        snapshot == null -> ScanInfo.WAITING
        snapshot.status == Synchronizer.Status.DISCONNECTED -> ScanInfo.OFFLINE
        snapshot.visibleSyncError != null -> ScanInfo.ERROR
        !snapshot.isChainTipFresh -> ScanInfo.WAITING
        snapshot.isFullySynced -> ScanInfo.COMPLETE
        snapshot.status != Synchronizer.Status.SYNCING -> ScanInfo.WAITING
        snapshot.restoringState == WalletRestoringState.RESTORING -> ScanInfo.RESTORE
        snapshot.restoringState == WalletRestoringState.RESYNCING -> ScanInfo.RESCAN
        else -> ScanInfo.SYNC
    }
