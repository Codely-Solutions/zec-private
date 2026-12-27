package co.electriccoin.zcash.ui.screen.migration.invalid

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import co.electriccoin.zcash.ui.common.model.migration.MigrationAttentionKind
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "es-w320dp-h540dp")
class MigrationRecoveryViewTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun recoveryDoesNotNeedACrossingLabelToContinue() {
        var continued = 0
        val recovery = MigrationTransferInvalidState(
            kind = MigrationAttentionKind.TRANSFER_EXPIRED,
            completedCount = 0,
            totalCount = 3,
            remainingCount = 0,
            invalidRange = null,
            onBack = {},
            onContinue = { continued++ },
        )
        val screen = mutableStateOf(recovery)
        compose.setContent { ZcashTheme { MigrationTransferInvalidView(screen.value) } }
        compose.onNodeWithText("Actualizar plan de migración", ignoreCase = true).assertExists()
        compose.onNodeWithText("Continuar", ignoreCase = true).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, continued)
            screen.value = recovery.copy(remainingCount = 2, invalidRange = stringRes("1, 3"))
        }
        compose.onNodeWithText("Las transferencias 1, 3 han caducado", substring = true).assertExists()
    }
}
