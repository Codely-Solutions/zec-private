package co.electriccoin.zcash.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.dialog
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import co.electriccoin.zcash.ui.common.usecase.NavigateToColorPickerUseCase
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProviderImpl
import co.electriccoin.zcash.ui.design.KeyboardManager
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.design.theme.colors.BrowserChromeColors
import co.electriccoin.zcash.ui.screen.ExternalUrl
import co.electriccoin.zcash.ui.screen.colorpicker.ColorPickerArgs
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.ErrorDialog
import co.electriccoin.zcash.ui.screen.error.SeedRecoveryResetArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.home.HomeArgs
import co.electriccoin.zcash.ui.screen.redeemgift.ScanGiftCardArgs
import co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScan
import co.electriccoin.zcash.ui.screen.swap.SwapReportHandoff
import co.electriccoin.zcash.ui.screen.transactionhistory.ActivityHistoryArgs
import co.electriccoin.zcash.ui.screen.transactionprogress.BoundTransactionProgressArgs
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NavigationResultDeliveryTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var controller: NavHostController

    @Test
    fun browserUsesCurrentRenderedAppearanceAndLeavesNavigationAvailable() {
        install()
        compose.runOnIdle {
            val host = Robolectric.buildActivity(Activity::class.java).setup()
            try {
                runTest {
                    val activity = host.get()
                    var renderedTheme = AppearanceMode.SYSTEM to false
                    val application = ApplicationStateProviderImpl()
                    application.onApplicationLifecycleChanged(Lifecycle.Event.ON_START)
                    val navigator = NavigatorImpl(
                        activity, controller, KeyboardManager(false, null),
                        browserAppearance = { renderedTheme },
                    )
                    val url = ExternalUrl("https://example.invalid/releases")
                    val open = NavigationCommand.Forward(listOf(url))

                    navigator.executeCommand(open)
                    val fallback = assertNotNull(shadowOf(activity).nextStartedActivity)
                    assertEquals(url.url, fallback.dataString)
                    assertEquals(
                        CustomTabsIntent.COLOR_SCHEME_SYSTEM,
                        fallback.getIntExtra(CustomTabsIntent.EXTRA_COLOR_SCHEME, -1),
                    )

                    renderedTheme = AppearanceMode.DARK to true
                    navigator.executeCommand(open)
                    val dark = assertNotNull(shadowOf(activity).nextStartedActivity)
                    assertEquals(
                        CustomTabsIntent.COLOR_SCHEME_DARK,
                        dark.getIntExtra(CustomTabsIntent.EXTRA_COLOR_SCHEME, -1),
                    )
                    val chrome = CustomTabsIntent.getColorSchemeParams(dark, CustomTabsIntent.COLOR_SCHEME_DARK)
                    assertEquals(BrowserChromeColors.oledDark.toArgb(), chrome.toolbarColor)

                    navigator.executeCommand(NavigationCommand.Forward(listOf(ActivityHistoryArgs)))
                    assertEquals(ActivityHistoryArgs, controller.currentBackStackEntry?.toRoute<ActivityHistoryArgs>())
                    navigator.executeCommand(NavigationCommand.Replace(listOf(url)))
                    assertNotNull(shadowOf(activity).nextStartedActivity)
                    assertEquals(HomeArgs, controller.currentBackStackEntry?.toRoute<HomeArgs>())
                    application.onApplicationLifecycleChanged(Lifecycle.Event.ON_STOP)
                    assertFalse(application.isInForeground.first())
                }
            } finally {
                host.pause().stop().destroy()
            }
        }
    }

    @Test
    fun aRefusedBrowserLaunchKeepsTheOriginatingRouteAndShowsFeedback() {
        install()
        compose.runOnIdle {
            val host = Robolectric.buildActivity(BrowserUnavailableActivity::class.java).setup()
            try {
                runTest {
                    val activity = host.get()
                    val application = ApplicationStateProviderImpl()
                    application.onApplicationLifecycleChanged(Lifecycle.Event.ON_START)
                    val navigator = NavigatorImpl(activity, controller, KeyboardManager(false, null))
                    val link = listOf(ExternalUrl("https://example.invalid/"))
                    val origin = controller.currentBackStackEntry

                    navigator.executeCommand(NavigationCommand.Forward(link))
                    assertEquals(origin, controller.currentBackStackEntry)
                    assertEquals(
                        activity.getString(R.string.general_could_not_open_link),
                        ShadowToast.getTextOfLatestToast(),
                    )

                    navigator.executeCommand(NavigationCommand.Replace(link))
                    assertEquals(origin, controller.currentBackStackEntry)
                    assertEquals(2, activity.launchAttempts)
                    application.onApplicationLifecycleChanged(Lifecycle.Event.ON_STOP)
                    assertFalse(application.isInForeground.first())
                }
            } finally {
                host.pause().stop().destroy()
            }
        }
    }

    class BrowserUnavailableActivity : Activity() {
        var launchAttempts = 0
            private set

        override fun startActivity(intent: Intent, options: Bundle?) {
            launchAttempts += 1
            throw ActivityNotFoundException()
        }
    }

    @Test
    fun navigationTracksOnlyTheExactTypedProgressIdentity() {
        install()
        compose.runOnIdle {
            val owner = object : LifecycleOwner {
                override val lifecycle = LifecycleRegistry(this)
            }
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
            val router = NavigationRouterImpl()
            val stopTracking = controller.trackActiveEntry(router, owner.lifecycle)
            try {
                controller.navigate(BoundTransactionProgressArgs("original"))
                assertEquals("original", router.activeEntry.value?.submissionProgressId)
                assertTrue(router.activeEntry.value?.hostResumed == true)

                owner.lifecycle.currentState = Lifecycle.State.CREATED
                assertEquals("original", router.activeEntry.value?.submissionProgressId)
                assertFalse(router.activeEntry.value?.hostResumed == true)
                owner.lifecycle.currentState = Lifecycle.State.RESUMED

                controller.navigate(BoundTransactionProgressArgs("unrelated"))
                assertEquals("unrelated", router.activeEntry.value?.submissionProgressId)
                controller.navigate(ScanGiftCardArgs(true))
                assertEquals(null, router.activeEntry.value?.submissionProgressId)
            } finally {
                stopTracking()
            }
        }
    }

    @Test
    fun reportHandoffRequiresOneUninterruptedForegroundVisit() {
        install()
        compose.runOnIdle {
            val owner = object : LifecycleOwner {
                override val lifecycle = LifecycleRegistry(this)
            }
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
            val router = NavigationRouterImpl()
            val stopTracking = controller.trackActiveEntry(router, owner.lifecycle)
            try {
                val canShare = router.bindReportHandoff { true }
                assertTrue(canShare())
                owner.lifecycle.currentState = Lifecycle.State.CREATED
                assertFalse(canShare())
                val fromBackground = router.bindReportHandoff { true }
                owner.lifecycle.currentState = Lifecycle.State.RESUMED
                assertFalse(canShare())
                assertFalse(fromBackground())
                val resumed = router.bindReportHandoff { true }
                assertTrue(resumed())
                controller.navigate(DeliveryOrigin)
                assertFalse(resumed())
                check(controller.popBackStack())
                assertFalse(resumed())
                assertTrue(router.bindReportHandoff { true }())
            } finally {
                stopTracking()
            }
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun automaticRecoveryWaitsWhenTheScannerAlreadyOwnsTheScreen() {
        install()
        compose.runOnIdle {
            runTest {
                val keyboard = KeyboardManager(isOpen = false, rootSoftwareKeyboardController = null)
                val navigator = NavigatorImpl(mockk<Activity>(), controller, keyboard)
                val requests = LaunchNavigationRequests()
                backgroundScope.launch {
                    requests.deliverOnChanges(
                        controller, true, { true }, navigator::executeLaunchCommand, NavigateToErrorUseCase(mockk()),
                    )
                }
                requests.requestGiftScan()
                runCurrent()
                assertEquals(ScanGiftCardArgs(true), controller.currentBackStackEntry?.toRoute<ScanGiftCardArgs>())

                val progress = DeliveryMigrationArgs("owner")
                requests.requestMigrationRecovery("owner", NavigationCommand.ReplaceAll(listOf(progress)))
                runCurrent()
                assertEquals(ScanGiftCardArgs(true), controller.currentBackStackEntry?.toRoute<ScanGiftCardArgs>())

                assertTrue(controller.popBackStack())
                runCurrent()
                assertEquals(progress, controller.currentBackStackEntry?.toRoute<DeliveryMigrationArgs>())

                controller.navigate(ScanGiftCardArgs(true))
                var ownsRecovery = true
                requests.requestMigrationRecovery("previous-owner", NavigationCommand.ReplaceAll(listOf(progress))) {
                    ownsRecovery
                }
                runCurrent()
                ownsRecovery = false
                assertTrue(controller.popBackStack())
                assertTrue(controller.popBackStack())
                runCurrent()
                assertEquals(HomeArgs, controller.currentBackStackEntry?.toRoute<HomeArgs>())
            }
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun seedRecoveryStaysVisibleUntilDismissedDespiteQueuedScannerAndMigration() {
        install()
        compose.runOnIdle {
            runTest {
                val keyboard = KeyboardManager(isOpen = false, rootSoftwareKeyboardController = null)
                val navigator = NavigatorImpl(mockk<Activity>(), controller, keyboard)
                val requests = LaunchNavigationRequests()
                val errors = NavigateToErrorUseCase(mockk())
                val mismatch = ErrorArgs.SeedRecoveryFailed { true }
                val recovery = errors.stage(mismatch) as ErrorDialog
                var hasAccess = false
                val migration = requests.beginMigrationProgress("owner")
                requests.updateSeedRecoveryError(recovery) { true }
                requests.requestGiftScan()
                backgroundScope.launch {
                    requests.deliverOnChanges(controller, true, { hasAccess }, navigator::executeLaunchCommand, errors)
                }
                runCurrent()
                assertEquals(HomeArgs, controller.currentBackStackEntry?.toRoute<HomeArgs>())

                hasAccess = true
                requests.updateSeedRecoveryError(recovery) { true }
                runCurrent()
                assertEquals(recovery, controller.currentBackStackEntry?.toRoute<ErrorDialog>())

                val progress = DeliveryMigrationArgs("owner")
                requests.finishMigrationProgress(migration, NavigationCommand.ReplaceAll(listOf(progress)))
                runCurrent()
                assertEquals(recovery, controller.currentBackStackEntry?.toRoute<ErrorDialog>())

                val review = errors.stageSeedReset(mismatch)
                assertTrue(navigator.executeLaunchCommand(NavigationCommand.Replace(listOf(review))) { true })
                errors.clear(recovery)
                runCurrent()
                assertEquals(review, controller.currentBackStackEntry?.toRoute<SeedRecoveryResetArgs>())

                assertTrue(navigator.executeLaunchCommand(errors.leaveSeedReset(review)) { true })
                runCurrent()
                val returned = checkNotNull(controller.currentBackStackEntry?.toRoute<ErrorDialog>())
                assertEquals(mismatch, errors.argsFor(returned))
                assertEquals(null, errors.seedResetOwner(review))
                assertTrue(controller.popBackStack())
                runCurrent()
                assertEquals(ScanGiftCardArgs(true), controller.currentBackStackEntry?.toRoute<ScanGiftCardArgs>())
                assertTrue(controller.popBackStack())
                assertEquals(progress, controller.currentBackStackEntry?.toRoute<DeliveryMigrationArgs>())

                val restoredReview = SeedRecoveryResetArgs("owner-absent-after-restore")
                controller.navigate(restoredReview)
                requests.requestGiftScan()
                runCurrent()
                assertEquals(restoredReview, controller.currentBackStackEntry?.toRoute<SeedRecoveryResetArgs>())
                assertTrue(controller.popBackStack())
                runCurrent()
                assertEquals(ScanGiftCardArgs(true), controller.currentBackStackEntry?.toRoute<ScanGiftCardArgs>())
            }
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun lateSubmissionResultWaitsForItsOwnEntryWithoutDisplacingTheScanner() {
        install()
        compose.runOnIdle {
            runTest {
                val navigation = collectOwnedNavigation()
                val home = checkNotNull(controller.currentBackStackEntry).id
                controller.navigate(DeliveryOrigin)
                val origin = checkNotNull(controller.currentBackStackEntry).id
                controller.navigate(ScanGiftCardArgs(true))
                var resultDeliveries = 0
                navigation.stageResultFrom(origin) {
                    resultDeliveries++
                    NavigationCommand.Replace(listOf(ActivityHistoryArgs))
                }
                navigation.stageResultFrom(home) { NavigationCommand.Forward(listOf(DeliveryMigrationArgs("home"))) }
                runCurrent()
                assertEquals(ScanGiftCardArgs(true), controller.currentBackStackEntry?.toRoute<ScanGiftCardArgs>())
                assertEquals(0, resultDeliveries)

                assertTrue(controller.popBackStack())
                runCurrent()
                assertEquals(ActivityHistoryArgs, controller.currentBackStackEntry?.toRoute<ActivityHistoryArgs>())
                assertEquals(1, resultDeliveries)

                assertTrue(controller.popBackStack())
                runCurrent()
                assertEquals(
                    DeliveryMigrationArgs("home"),
                    controller.currentBackStackEntry?.toRoute<DeliveryMigrationArgs>(),
                )
                assertEquals(1, resultDeliveries)
            }
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun poppedSigningDialogKeepsItsCommittedResultWithTheUnderlyingReview() {
        install()
        compose.runOnIdle {
            runTest {
                var resumed = false
                val router = collectOwnedNavigation { resumed }
                controller.navigate(DeliveryOrigin)
                val review = checkNotNull(controller.currentBackStackEntry).id
                controller.navigate(DeliverySigningSheet)
                val dialog = checkNotNull(router.activeEntry.value)
                assertEquals(review, dialog.contentEntryId)
                assertTrue(dialog.id != review)

                var deliveries = 0
                router.stageResultFrom(dialog.id, retainAfterSourceCloses = true) {
                    deliveries++
                    NavigationCommand.Replace(listOf(ActivityHistoryArgs))
                }
                runCurrent()
                controller.navigate(ScanGiftCardArgs(true))
                assertEquals(review, controller.previousBackStackEntry?.id)
                router.discardResultFrom(dialog.id, dialog.contentEntryId)

                resumed = true
                runCurrent()
                assertEquals(ScanGiftCardArgs(true), controller.currentBackStackEntry?.toRoute<ScanGiftCardArgs>())
                assertEquals(0, deliveries)
                assertTrue(controller.popBackStack())
                runCurrent()
                assertEquals(ActivityHistoryArgs, controller.currentBackStackEntry?.toRoute<ActivityHistoryArgs>())
                assertEquals(1, deliveries)
            }
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun acknowledgedBackDoesNotPopAnExternalScannerCoveringItsOrigin() {
        install()
        compose.runOnIdle {
            runTest {
                val router = NavigationRouterImpl()
                val keyboard = KeyboardManager(isOpen = false, rootSoftwareKeyboardController = null)
                val navigator = NavigatorImpl(mockk<Activity>(), controller, keyboard)
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    router.observePipeline().collect { command ->
                        if (command is CustomNavigationCommand) navigator.executeCommand(command)
                    }
                }
                val home = checkNotNull(controller.currentBackStackEntry).id
                controller.navigate(DeliveryOrigin)
                val origin = checkNotNull(controller.currentBackStackEntry).id
                controller.navigate(ScanGiftCardArgs(true))

                assertFalse(router.commitFrom(origin) { NavigationCommand.Back })
                assertEquals(ScanGiftCardArgs(true), controller.currentBackStackEntry?.toRoute<ScanGiftCardArgs>())
                assertTrue(controller.popBackStack())
                assertTrue(router.commitFrom(origin) { NavigationCommand.Back })
                assertEquals(home, controller.currentBackStackEntry?.id)
            }
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun pickerLaunchAndDismissalRequireTheCurrentNavigationEntry() {
        install()
        compose.runOnIdle {
            runTest {
                val router = NavigationRouterImpl()
                val keyboard = KeyboardManager(isOpen = false, rootSoftwareKeyboardController = null)
                val navigator = NavigatorImpl(mockk<Activity>(), controller, keyboard)
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    router.observePipeline().collect { command ->
                        if (command is CustomNavigationCommand) navigator.executeCommand(command)
                    }
                }
                val picker = NavigateToColorPickerUseCase(router)
                val owner = checkNotNull(controller.currentBackStackEntry).id
                controller.navigate(DeliverySigningSheet)
                assertTrue(picker(null, owner).toList().isEmpty())
                assertEquals(DeliverySigningSheet, controller.currentBackStackEntry?.toRoute<DeliverySigningSheet>())
                assertTrue(controller.popBackStack())

                val values = mutableListOf<Color>()
                val picks = backgroundScope.launch { picker(null, owner).toList(values) }
                runCurrent()
                val pickerEntry = checkNotNull(controller.currentBackStackEntry)
                val args = pickerEntry.toRoute<ColorPickerArgs>()
                controller.navigate(DeliverySigningSheet)
                assertFalse(picker.dismiss(args, pickerEntry.id))
                assertFalse(picks.isCompleted)
                assertTrue(controller.popBackStack())
                picker.onPicked(Color.Green, args)
                assertTrue(picker.dismiss(args, pickerEntry.id))
                picker.onClosed(args)
                runCurrent()

                assertEquals(listOf(Color.Green), values)
                assertTrue(picks.isCompleted)
                assertEquals(owner, controller.currentBackStackEntry?.id)
            }
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun acceptedBackCannotPopTheDestinationOfAnEarlierOwnedResult() {
        install()
        compose.runOnIdle {
            runTest {
                val router = NavigationRouterImpl()
                val keyboard = KeyboardManager(isOpen = false, rootSoftwareKeyboardController = null)
                val navigator = NavigatorImpl(mockk<Activity>(), controller, keyboard)
                val stopTracking = controller.trackActiveEntry(router)
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    try {
                        router.collectPendingForwards(navigator) { true }
                    } finally {
                        stopTracking()
                    }
                }
                val accepted = CompletableDeferred<BaseNavigationCommand>()
                val proceed = CompletableDeferred<Unit>()
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    router.observePipeline().collect { command ->
                        accepted.complete(command)
                        proceed.await()
                        when (command) {
                            is CustomNavigationCommand -> navigator.executeCommand(command)
                            is NavigationCommand -> navigator.executeCommand(command)
                        }
                    }
                }
                controller.navigate(DeliveryOrigin)
                val origin = checkNotNull(controller.currentBackStackEntry).id
                router.backFrom(origin)
                assertTrue(accepted.isCompleted)

                router.stageResultFrom(origin) { NavigationCommand.Forward(listOf(ActivityHistoryArgs)) }
                runCurrent()
                proceed.complete(Unit)
                runCurrent()
                assertEquals(ActivityHistoryArgs, controller.currentBackStackEntry?.toRoute<ActivityHistoryArgs>())

                assertTrue(controller.popBackStack())
                router.backFrom(origin)
                runCurrent()
                assertEquals(HomeArgs, controller.currentBackStackEntry?.toRoute<HomeArgs>())
            }
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aStagedResultWaitsForTheSameLiveEntryAndResumedSelection() {
        install()
        compose.runOnIdle {
            runTest {
                val router = collectOwnedNavigation()
                controller.navigate(DeliveryOrigin)
                val origin = checkNotNull(controller.currentBackStackEntry).id
                val selectionReady = mutableStateOf(false)
                router.stageResultFrom(origin, deliveryReady = { selectionReady.value }) {
                    NavigationCommand.Forward(listOf(ActivityHistoryArgs))
                }
                runCurrent()
                assertEquals(origin, controller.currentBackStackEntry?.id)

                controller.navigate(DeliverySigningSheet)
                selectionReady.value = true
                Snapshot.sendApplyNotifications()
                runCurrent()
                assertEquals(DeliverySigningSheet, controller.currentBackStackEntry?.toRoute<DeliverySigningSheet>())
                selectionReady.value = false
                Snapshot.sendApplyNotifications()
                assertTrue(controller.popBackStack())
                runCurrent()
                assertEquals(origin, controller.currentBackStackEntry?.id)

                selectionReady.value = true
                Snapshot.sendApplyNotifications()
                runCurrent()
                assertEquals(ActivityHistoryArgs, controller.currentBackStackEntry?.toRoute<ActivityHistoryArgs>())
                assertTrue(controller.popBackStack())
                runCurrent()
                assertEquals(origin, controller.currentBackStackEntry?.id)
            }
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun swapReportRevokesImmediatelyAndBackWaitsForItsOwnDialog() {
        install()
        compose.runOnIdle {
            runTest {
                var canCommit = false
                val router = collectOwnedNavigation { canCommit }
                controller.navigate(DeliverySigningSheet)
                val entry = requireNotNull(controller.currentBackStackEntry).id
                val report = SwapReportHandoff(router, entry)
                val canShare = report.capture(router.activeEntry.value) { true }
                assertTrue(canShare())

                report.dismiss()
                runCurrent()
                assertFalse(canShare())
                assertEquals(entry, controller.currentBackStackEntry?.id)

                val covering = DeliveryMigrationWarning("temporary-cover")
                controller.navigate(covering)
                canCommit = true
                runCurrent()
                assertEquals(covering, controller.currentBackStackEntry?.toRoute<DeliveryMigrationWarning>())

                assertTrue(controller.popBackStack())
                runCurrent()
                assertEquals(HomeArgs, controller.currentBackStackEntry?.toRoute<HomeArgs>())
            }
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aServerPickerOpenedFromTheRecoveryDialogReturnsToTheHostedOrigin() {
        install()
        compose.runOnIdle {
            runTest {
                val router = collectOwnedNavigation()
                val recovery = DeliveryMigrationArgs("original")
                val warning = DeliveryMigrationWarning("the-recovery")
                controller.navigate(recovery)
                val origin = checkNotNull(controller.currentBackStackEntry).id
                router.stageResultFrom(origin) { NavigationCommand.Forward(listOf(warning)) }
                runCurrent()
                val warningEntry = checkNotNull(controller.currentBackStackEntry)
                assertEquals(warning, warningEntry.toRoute<DeliveryMigrationWarning>())

                router.stageResultFrom(warningEntry.id) { NavigationCommand.Forward(listOf(ActivityHistoryArgs)) }
                runCurrent()
                assertEquals(ActivityHistoryArgs, controller.currentBackStackEntry?.toRoute<ActivityHistoryArgs>())
                assertTrue(controller.popBackStack())
                assertEquals(origin, controller.currentBackStackEntry?.id)
                assertEquals(recovery, controller.currentBackStackEntry?.toRoute<DeliveryMigrationArgs>())
                router.stageResultFrom(origin) { NavigationCommand.Forward(listOf(warning)) }
                runCurrent()
                assertEquals(warning, controller.currentBackStackEntry?.toRoute<DeliveryMigrationWarning>())
            }
        }
    }

    @Test
    fun retiringOnlyAnInterruptedLookupReleasesQueuedScansInOrder() {
        install()
        compose.runOnIdle {
            runTest {
                val keyboard = KeyboardManager(isOpen = false, rootSoftwareKeyboardController = null)
                val navigator = NavigatorImpl(mockk<Activity>(), controller, keyboard)
                val requests = LaunchNavigationRequests()
                val delivered = mutableListOf<NavigationCommand>()
                suspend fun deliver() {
                    requests.deliver(walletReady = true, hasAppAccess = { true }) { command, isCurrent ->
                        navigator.executeLaunchCommand(command, isCurrent).also { if (it) delivered += command }
                    }
                }

                requests.requestGiftScan()
                val interrupted = requests.beginMigrationProgress("original")
                requests.requestThirdPartyScan()
                deliver()
                assertTrue(delivered.isEmpty())

                val replacement = assertNotNull(requests.resumeMigrationLookup(interrupted))
                val progress = NavigationCommand.ReplaceAll(listOf(DeliveryMigrationArgs("original")))
                requests.finishMigrationProgress(interrupted, progress)
                requests.abandonMigrationLookup(interrupted)
                assertEquals(replacement, requests.resolvingMigrationNotice)
                assertEquals(null, requests.resumeMigrationLookup(interrupted))
                deliver()
                assertTrue(delivered.isEmpty())

                requests.finishMigrationProgress(replacement, progress)
                requests.abandonMigrationLookup(replacement)
                assertEquals(progress, requests.changes.value.single { it.migrationNotice === replacement }.command)
                assertEquals(null, requests.resumeMigrationLookup(replacement))

                val newer = requests.beginMigrationProgress("other")
                requests.abandonMigrationLookup(replacement)
                assertEquals(newer, requests.resolvingMigrationNotice)

                requests.abandonMigrationLookup(newer)
                deliver()
                deliver()
                assertEquals(
                    listOf<NavigationCommand>(
                        NavigationCommand.Forward(listOf(ScanGiftCardArgs(true))),
                        NavigationCommand.Forward(listOf(ThirdPartyScan)),
                    ),
                    delivered,
                )
            }
        }
    }

    private fun install() {
        compose.setContent {
            controller = rememberNavController()
            NavHost(controller, startDestination = HomeArgs) {
                composable<HomeArgs> { Text("Wallet home") }
                composable<SeedRecoveryResetArgs> { Text("Wallet reset review") }
                composable<DeliveryMigrationArgs> { Text("Migration progress") }
                composable<DeliveryOrigin> { Text("Signing") }
                dialog<DeliverySigningSheet> { Text("Hardware signing") }
                dialog<DeliveryMigrationWarning> { Text("Custom migration server") }
                dialog<ColorPickerArgs> { Text("Color picker") }
                dialog<ErrorDialog> { Text("Seed recovery") }
                composable<ScanGiftCardArgs> { Text("External scan") }
                composable<ThirdPartyScan> { Text("Payment scan") }
                composable<ActivityHistoryArgs> { Text("Activity history") }
                composable<BoundTransactionProgressArgs> { Text("Transaction progress") }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.collectOwnedNavigation(canCommit: () -> Boolean = { true }): NavigationRouterImpl {
        val router = NavigationRouterImpl()
        val stopTracking = controller.trackActiveEntry(router)
        val keyboard = KeyboardManager(isOpen = false, rootSoftwareKeyboardController = null)
        val navigator = NavigatorImpl(mockk<Activity>(), controller, keyboard)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            try {
                router.collectPendingForwards(navigator, canCommit)
            } finally {
                stopTracking()
            }
        }
        return router
    }
}

@Serializable
internal data class DeliveryMigrationArgs(val owner: String)

@Serializable
internal data object DeliveryOrigin

@Serializable
internal data object DeliverySigningSheet

@Serializable
internal data class DeliveryMigrationWarning(val recoveryId: String)
