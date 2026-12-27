package co.electriccoin.zcash.ui.screen.walletbackup

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.SeedTextState
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h720dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecoveryCopyWarningTest {
    @get:Rule val compose = createComposeRule()


    @Test
    @Config(qualifiers = "es-w320dp-h560dp")
    fun riskIsVisibleBeforeCopyingOnSmallScreens() {
        val app = RuntimeEnvironment.getApplication()
        val state = WalletBackupState(
            seed = SeedTextState(seed = (1..24).joinToString(" ") { "demo" }, isRevealed = true),
            birthday = SeedSecretState(stringRes("Height"), stringRes("1234"), true, null, null),
            info = IconButtonState(icon = co.electriccoin.zcash.ui.design.R.drawable.ic_info, onClick = {}),
            secondaryButton = null,
            primaryButton = ButtonState(stringRes("OK")),
            onBack = {},
            copyPhrase = ButtonState(stringRes(R.string.recovery_copy_phrase)),
            copyBirthday = ButtonState(stringRes(R.string.recovery_copy_birthday))
        )
        val current = androidx.compose.runtime.mutableStateOf(state)
        compose.setContent { ZcashTheme { WalletBackupView(current.value) } }
        val notice = compose.onNodeWithText(app.getString(R.string.recovery_copy_notice))
        val phrase = compose.onNodeWithText("Copiar frase de recuperación")
        phrase.performScrollTo().assertIsDisplayed()
        notice.assertIsDisplayed()
        assertTrue(notice.getUnclippedBoundsInRoot().bottom <= phrase.getUnclippedBoundsInRoot().top)
        compose.runOnIdle { current.value = state.copy(copyPhrase = null, copyBirthday = null) }
        notice.assertDoesNotExist()
        phrase.assertDoesNotExist()
    }
}
