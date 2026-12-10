package co.electriccoin.zcash.ui

import android.os.Parcel
import androidx.navigation.NavHostController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.DialogNavigator
import androidx.navigation.compose.composable
import androidx.navigation.compose.dialog
import androidx.navigation.createGraph
import androidx.navigation.navigation
import androidx.navigation.toRoute
import cash.z.ecc.android.bip39.Mnemonics
import cash.z.ecc.android.sdk.model.SeedPhrase
import co.electriccoin.zcash.ui.common.viewmodel.SecretState
import co.electriccoin.zcash.ui.design.KeyboardManager
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.onboarding.Onboarding
import co.electriccoin.zcash.ui.screen.restore.date.RestoreDateArgs
import co.electriccoin.zcash.ui.screen.restore.estimation.RestoreEstimationArgs
import co.electriccoin.zcash.ui.screen.restore.height.RestoreHeight
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSeedArgs
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSession
import co.electriccoin.zcash.ui.screen.restore.tor.RestoreTorArgs
import co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScan
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RestoreSavedStateTest {
    @Test
    fun navigationSavesOnlyOpaqueSessionIdAndProcessLossReturnsToSeedEntry() {
        val first = newController().also { it.graph = restoreGraph(it) }
        val phrase = Mnemonics.MnemonicCode(ByteArray(32)).words.joinToString(" ") { it.concatToString() }
        val seed = SeedPhrase.new(phrase)
        val session = RestoreSession()
        val sessionId = session.start(seed)
        first.navigate(RestoreHeight(sessionId))
        first.navigate(RestoreDateArgs(sessionId))
        first.navigate(RestoreEstimationArgs(sessionId, BLOCK_HEIGHT))
        first.navigate(RestoreTorArgs(sessionId, BLOCK_HEIGHT))

        val parcel = Parcel.obtain()
        val restored = newController()
        try {
            parcel.writeBundle(assertNotNull(first.saveState()))
            val serialized = parcel.marshall()
            assertFalse(serialized.toString(Charsets.UTF_8).contains(phrase))
            assertFalse(serialized.toString(Charsets.UTF_16LE).contains(phrase))
            parcel.setDataPosition(0)
            restored.restoreState(parcel.readBundle(javaClass.classLoader))
        } finally {
            parcel.recycle()
        }
        restored.graph = restoreGraph(restored)
        assertEquals(sessionId, restored.getBackStackEntry(RestoreHeight(sessionId)).toRoute<RestoreHeight>().sessionId)
        assertEquals(
            sessionId,
            restored.getBackStackEntry(RestoreDateArgs(sessionId)).toRoute<RestoreDateArgs>().sessionId
        )
        assertEquals(
            sessionId,
            restored.getBackStackEntry(RestoreEstimationArgs(sessionId, BLOCK_HEIGHT))
                .toRoute<RestoreEstimationArgs>().sessionId
        )
        assertEquals(RestoreTorArgs(sessionId, BLOCK_HEIGHT), restored.currentBackStackEntry?.toRoute<RestoreTorArgs>())
        assertEquals(seed, session.resolve(sessionId))
        assertNull(RestoreSession().resolve(sessionId))

        restored.returnToRestoreSeed()

        assertEquals(RestoreSeedArgs, restored.currentBackStackEntry?.toRoute<RestoreSeedArgs>())
    }

    @Test
    fun interruptedSetupReplacesRestoredFormAndKeepsInProcessSetup() {
        val first = newController().also { it.graph = onboardingGraph(it) }
        val form = RestoreTorArgs("prior-session", BLOCK_HEIGHT)
        first.navigate(RestoreSeedArgs)
        first.navigate(form)
        first.showWalletRoot(SecretState.SETTING_UP) { error("Live setup must stay open") }
        assertEquals(form, first.currentBackStackEntry?.toRoute<RestoreTorArgs>())

        val restored = newController().apply {
            restoreState(assertNotNull(first.saveState()))
            graph = onboardingGraph(this)
        }
        assertEquals(form, restored.currentBackStackEntry?.toRoute<RestoreTorArgs>())

        restored.showWalletRoot(SecretState.INCOMPLETE) {}
        assertTrue(restored.currentDestination?.hasRoute<Onboarding>() == true)
        assertNull(restored.previousBackStackEntry)
        restored.showWalletRoot(SecretState.INCOMPLETE) { error("Continue is already open") }
    }

    @Test
    fun paymentScanWaitsForTheContinueRootAndSurvivesRemount() = runTest {
        val controller = newController().apply { graph = onboardingGraph(this) }
        val stale = RestoreTorArgs("prior-session", BLOCK_HEIGHT)
        controller.navigate(RestoreSeedArgs)
        controller.navigate(stale)
        val queue = LaunchNavigationRequests()
        val navigator = NavigatorImpl(mockk(), controller, mockk<KeyboardManager>(relaxed = true))
        val deliver = suspend {
            queue.deliver(
                walletReady = false,
                hasAppAccess = controller::hasInterruptedSetupRoot,
                navigate = navigator::executeLaunchCommand,
            )
        }
        queue.requestThirdPartyScan()
        deliver()
        assertEquals(stale, controller.currentBackStackEntry?.toRoute<RestoreTorArgs>())

        controller.showWalletRoot(SecretState.INCOMPLETE) {}
        deliver()
        val originalScanner = assertNotNull(controller.currentBackStackEntry)
        assertTrue(originalScanner.destination.hasRoute<ThirdPartyScan>())
        assertTrue(queue.changes.value.isEmpty())

        queue.requestThirdPartyScan()
        deliver()
        controller.showWalletRoot(SecretState.INCOMPLETE) { error("Keep the acknowledged scan") }
        assertEquals(originalScanner, controller.currentBackStackEntry)
        assertTrue(queue.changes.value.isEmpty())
        assertTrue(controller.popBackStack())
        assertTrue(controller.currentDestination?.hasRoute<Onboarding>() == true)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aPaymentLinkWaitsForRestoreAndDoesNotPopTheTorDialog() = runTest {
        val controller = newController().apply { graph = onboardingGraph(this) }
        val form = RestoreTorArgs("restore-session", BLOCK_HEIGHT)
        controller.navigate(RestoreSeedArgs)
        controller.navigate(form)
        val queue = LaunchNavigationRequests()
        val navigator = NavigatorImpl(mockk(), controller, mockk<KeyboardManager>(relaxed = true))
        val errors = mockk<NavigateToErrorUseCase>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            queue.deliverOnChanges(
                navController = controller,
                walletReady = false,
                hasAppAccess = { true },
                navigate = navigator::executeLaunchCommand,
                errors = errors,
            )
        }

        queue.requestThirdPartyScan()
        runCurrent()
        assertEquals(form, controller.currentBackStackEntry?.toRoute<RestoreTorArgs>())
        assertEquals(1, queue.changes.value.size)

        assertTrue(controller.popBackStack())
        runCurrent()
        assertTrue(controller.currentDestination?.hasRoute<RestoreSeedArgs>() == true)
        assertEquals(1, queue.changes.value.size)

        assertTrue(controller.popBackStack())
        runCurrent()
        assertTrue(controller.currentDestination?.hasRoute<ThirdPartyScan>() == true)
        assertTrue(controller.previousBackStackEntry?.destination?.hasRoute<Onboarding>() == true)
        assertTrue(queue.changes.value.isEmpty())
    }

    private fun newController() = NavHostController(RuntimeEnvironment.getApplication()).apply {
        navigatorProvider.addNavigator(ComposeNavigator())
        navigatorProvider.addNavigator(DialogNavigator())
    }

    private fun restoreGraph(controller: NavHostController) =
        controller.createGraph(startDestination = RestoreSeedArgs) {
            composable<RestoreSeedArgs> { }
            composable<RestoreHeight> { }
            composable<RestoreDateArgs> { }
            composable<RestoreEstimationArgs> { }
            composable<RestoreTorArgs> { }
        }

    private fun onboardingGraph(controller: NavHostController) =
        controller.createGraph(startDestination = OnboardingGraph) {
            navigation<OnboardingGraph>(startDestination = Onboarding) {
                composable<Onboarding> { }
                composable<RestoreSeedArgs> { }
                dialog<RestoreTorArgs> { }
                composable<ThirdPartyScan> { }
            }
        }

    private companion object {
        const val BLOCK_HEIGHT = 500_000L
    }
}
