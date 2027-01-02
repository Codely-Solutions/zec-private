package co.electriccoin.zcash.ui

import co.electriccoin.zcash.ui.screen.swap.orconfirmation.BoundDepositArgs
import co.electriccoin.zcash.ui.screen.swap.orconfirmation.ORSwapConfirmationArgs
import android.os.Bundle
import android.os.Parcel
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.navigation
import androidx.navigation.toRoute
import cash.z.ecc.android.bip39.Mnemonics
import cash.z.ecc.android.sdk.model.SeedPhrase
import co.electriccoin.zcash.ui.common.viewmodel.SecretState
import co.electriccoin.zcash.ui.screen.connecthw.HWWalletEnrollment
import co.electriccoin.zcash.ui.screen.connecthw.HWWalletEnrollmentNavType
import co.electriccoin.zcash.ui.screen.connecthw.neworactive.HWNewOrActiveArgs
import co.electriccoin.zcash.ui.screen.home.HomeArgs
import co.electriccoin.zcash.ui.screen.selectkeystoneaccount.SelectKeystoneAccount
import co.electriccoin.zcash.ui.screen.onboarding.Onboarding
import co.electriccoin.zcash.ui.screen.restore.date.RestoreDateArgs
import co.electriccoin.zcash.ui.screen.restore.estimation.RestoreEstimationArgs
import co.electriccoin.zcash.ui.screen.restore.height.RestoreHeight
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSeedArgs
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSession
import co.electriccoin.zcash.ui.screen.restore.tor.RestoreTorArgs
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RestoreNavigationPrivacyTest {
    @Test
    fun keystoneScanReferenceSurvivesAndroidRouteRestoration() {
        val controller = newController().also { it.graph = hardwareGraph(it) }
        val scan = SelectKeystoneAccount(java.util.UUID.randomUUID().toString())
        val birthday = HWNewOrActiveArgs(HWWalletEnrollment.Keystone(scan.scanId))
        controller.navigate(scan)
        controller.navigate(birthday)
        val restored = newController()
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(assertNotNull(controller.saveState()))
            parcel.setDataPosition(0)
            restored.restoreState(parcel.readBundle(javaClass.classLoader))
        } finally {
            parcel.recycle()
        }
        restored.graph = hardwareGraph(restored)
        assertEquals(birthday, restored.currentBackStackEntry?.toRoute<HWNewOrActiveArgs>())
        assertEquals(scan, restored.previousBackStackEntry?.toRoute<SelectKeystoneAccount>())
    }

    private fun hardwareGraph(controller: NavHostController) = controller.createGraph(startDestination = HomeArgs) {
        composable<HomeArgs> {}
        composable<SelectKeystoneAccount> {}
        composable<HWNewOrActiveArgs>(typeMap = HWWalletEnrollmentNavType.typeMap) {}
    }

    @Test
    fun aNewRecoveryStartsWithItsOwnTorChoice() {
        val phrase = Mnemonics.MnemonicCode(ByteArray(32)).words.joinToString(" ") { it.concatToString() }
        val seed = SeedPhrase.new(phrase)
        val owner = RestoreSession()
        val original = owner.start(seed)
        val previous = assertNotNull(owner.torChoice(original))
        previous.value = true
        assertSame(previous, owner.torChoice(owner.start(seed)))
        owner.clear(original)
        val next = owner.start(seed)
        assertNull(owner.torChoice(original))
        assertFalse(assertNotNull(owner.torChoice(next)).value)
    }

    @Test
    fun navigationSavesOnlyTheOpaqueSessionAndReopensSeedAfterProcessLoss() {
        val controller = newController().also { it.graph = graph(it) }
        controller.navigate(RestoreSeedArgs)
        val phrase = Mnemonics.MnemonicCode(ByteArray(32)).words.joinToString(" ") { it.concatToString() }
        val seed = SeedPhrase.new(phrase)
        val owner = RestoreSession()
        val token = owner.start(seed)
        controller.navigate(RestoreHeight(token))
        controller.navigate(RestoreDateArgs(token))
        controller.navigate(RestoreEstimationArgs(token, BLOCK_HEIGHT))
        controller.navigate(RestoreTorArgs(token, BLOCK_HEIGHT))

        val restored = newController()
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(assertNotNull(controller.saveState()))
            val serialized = parcel.marshall()
            assertFalse(serialized.toString(Charsets.UTF_8).contains(phrase))
            assertFalse(serialized.toString(Charsets.UTF_16LE).contains(phrase))
            parcel.setDataPosition(0)
            restored.restoreState(parcel.readBundle(javaClass.classLoader))
        } finally {
            parcel.recycle()
        }
        restored.graph = graph(restored)
        assertEquals(RestoreTorArgs(token, BLOCK_HEIGHT), restored.currentBackStackEntry?.toRoute<RestoreTorArgs>())
        assertSame(seed, owner.resolve(token))
        assertNull(RestoreSession().resolve(token))
        restored.recoverMissingRestoreSession(SecretState.NONE)
        assertEquals(RestoreSeedArgs, restored.currentBackStackEntry?.toRoute<RestoreSeedArgs>())
        owner.clear(token)
        assertNull(owner.resolve(token))
    }

    @Test
    fun legacyDepositStackRestoresWithoutGrantingItANewQuote() {
        val original = newController()
        original.graph = original.createGraph(startDestination = Onboarding) {
            composable<Onboarding> { }
            composable<ORSwapConfirmationArgs> { }
        }
        original.navigate(ORSwapConfirmationArgs)
        val restored = newController()
        restored.restoreState(assertNotNull(original.saveState()))
        restored.graph = restored.createGraph(startDestination = Onboarding) {
            composable<Onboarding> { }
            composable<ORSwapConfirmationArgs> { }
            composable<BoundDepositArgs> { }
        }
        assertEquals(ORSwapConfirmationArgs, restored.currentBackStackEntry?.toRoute<ORSwapConfirmationArgs>())
        restored.navigate(BoundDepositArgs("new"))
        assertEquals("new", restored.currentBackStackEntry?.savedStateHandle?.get<String>("publicationId"))
    }

    @Test
    fun activityOnlyRestoresSavedStateWithTheCurrentRouteFormat() {
        val previous = Bundle().apply { putString("older-restore-route", "synthetic") }
        assertNull(MainActivity.restorableNavigationState(previous))
        val release51 = Bundle().apply { putInt("wallet_navigation_state_version", 2) }
        assertNull(MainActivity.restorableNavigationState(release51))
        val beforeErrorTokens = Bundle().apply { putInt("wallet_navigation_state_version", 3) }
        assertNull(MainActivity.restorableNavigationState(beforeErrorTokens))
        val unboundWalkthrough = Bundle().apply { putInt("wallet_navigation_state_version", 4) }
        assertNull(MainActivity.restorableNavigationState(unboundWalkthrough))
        val current = Bundle()
        MainActivity.stampNavigationState(current)
        assertSame(current, MainActivity.restorableNavigationState(current))
    }

    private fun newController() = NavHostController(RuntimeEnvironment.getApplication()).apply {
        setViewModelStore(androidx.lifecycle.ViewModelStore())
        navigatorProvider.addNavigator(ComposeNavigator())
    }

    private fun graph(controller: NavHostController) = controller.createGraph(startDestination = OnboardingGraph) {
        navigation<OnboardingGraph>(startDestination = Onboarding) {
            composable<Onboarding> { }
            composable<RestoreSeedArgs> { }
            composable<RestoreHeight> { }
            composable<RestoreDateArgs> { }
            composable<RestoreEstimationArgs> { }
            composable<RestoreTorArgs> { }
        }
    }

    private companion object {
        const val BLOCK_HEIGHT = 500_000L
    }
}
