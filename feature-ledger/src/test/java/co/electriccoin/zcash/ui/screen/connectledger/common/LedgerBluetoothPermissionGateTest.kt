package co.electriccoin.zcash.ui.screen.connectledger.common

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationRouterImpl
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LedgerBluetoothPermissionGateTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val original = ActiveNavigationEntry("ledger", null)
    private val covering = ActiveNavigationEntry("scanner", null)
    private val router = NavigationRouterImpl()
    private var observer = router.registerEntryObserver()
    private val permission = mutableStateOf<LedgerBluetoothRequest?>(null)
    private val enable = mutableStateOf<LedgerBluetoothRequest?>(null)
    private val registry = RecordingRegistry()
    private val prompts = LedgerBluetoothPromptState()
    private val restoration = StateRestorationTester(compose)
    private val gateMounted = mutableStateOf(true)
    private var allowed = true
    private var enabled = 0
    private var enableDeclined = 0
    private var denials = 0
    private var grants = 0

    @Test
    fun initialPermissionLaunchWaitsForItsCurrentRoute() {
        showGate(covering)
        compose.runOnIdle { assertEquals(emptyList(), registry.permissions) }
        compose.runOnIdle { observer.update(original) }
        compose.runOnIdle { assertEquals(1, registry.permissions.size) }
    }

    @Test
    fun returningToScanCanRequestPermissionsAfterItsFirstAnswerWasRevoked() {
        showGate(original)
        compose.runOnIdle {
            observer.update(covering)
            registry.dispatchResult(registry.permissions.single(), mapOf(Manifest.permission.BLUETOOTH_SCAN to false))
        }
        compose.runOnIdle {
            assertEquals(0, denials)
            observer.update(original)
        }
        compose.runOnIdle {
            assertEquals(0, denials)
            assertEquals(2, registry.permissions.size)
        }
    }

    @Test
    fun coveredOrClosingRouteCannotLaunchItsOldRetry() {
        showGate(original)
        compose.runOnIdle {
            registry.dispatchResult(registry.permissions.single(), mapOf(Manifest.permission.BLUETOOTH_SCAN to false))
        }
        compose.runOnIdle {
            assertEquals(1, denials)
            permission.value = permission.value.nextAt(router, original.id)
            observer.update(covering)
            observer.update(original)
        }
        compose.runOnIdle {
            assertEquals(1, registry.permissions.size)
            permission.value = permission.value.nextAt(router, original.id)
            allowed = false
        }
        compose.runOnIdle {
            assertEquals(1, registry.permissions.size)
            allowed = true
            permission.value = permission.value.nextAt(router, original.id)
        }
        compose.runOnIdle {
            assertEquals(2, registry.permissions.size)
            observer.update(original.copy(hostResumed = false))
        }
        val beforeResume = compose.runOnIdle { denials }
        compose.runOnIdle { observer.update(original) }
        compose.runOnIdle {
            assertEquals(beforeResume, denials)
            registry.dispatchResult(registry.permissions.last(), mapOf(Manifest.permission.BLUETOOTH_SCAN to false))
        }
        compose.runOnIdle { assertEquals(beforeResume + 1, denials) }
    }

    @Test
    fun returningToScanObservesGrantedPermissionsOnTheNewVisit() {
        showGate(original, granted = true)
        compose.runOnIdle {
            assertEquals(1, grants)
            observer.update(covering)
            observer.update(original)
        }
        compose.runOnIdle {
            assertEquals(2, grants)
            assertEquals(emptyList(), registry.permissions)
        }
    }

    @Test
    fun returningFromSettingsWithUnchangedDenialRestoresThePermissionUi() {
        showGate(original)
        compose.runOnIdle {
            registry.dispatchResult(registry.permissions.single(), mapOf(Manifest.permission.BLUETOOTH_SCAN to false))
        }
        compose.runOnIdle {
            assertEquals(1, denials)
            observer.update(original.copy(hostResumed = false))
        }
        compose.runOnIdle { observer.update(original) }
        compose.runOnIdle {
            assertEquals(2, denials)
            assertEquals(1, registry.permissions.size)
        }
    }

    @Test
    fun permissionResultRecordedBeforeRecreationIsDeliveredOnceAfterResume() {
        showGate(original)
        compose.runOnIdle {
            observer.update(original.copy(hostResumed = false))
            registry.dispatchResult(registry.permissions.single(), mapOf(Manifest.permission.BLUETOOTH_SCAN to false))
        }
        recreateGate()
        compose.runOnIdle {
            assertEquals(0, denials)
            observer.update(original)
        }
        compose.runOnIdle {
            assertEquals(1, denials)
            assertEquals(1, registry.permissions.size)
        }
    }

    @Test
    fun bluetoothEnableResultWaitsForTheSameRouteAndDropsAReplacedOwner() {
        showGate(original)
        compose.runOnIdle {
            registry.dispatchResult(registry.permissions.single(), mapOf(Manifest.permission.BLUETOOTH_SCAN to false))
            enable.value = enable.value.nextAt(router, original.id)
            observer.update(covering)
            observer.update(original)
        }
        compose.runOnIdle {
            assertEquals(emptyList(), registry.enable)
            enable.value = enable.value.nextAt(router, original.id)
        }
        compose.runOnIdle {
            observer.update(original.copy(hostResumed = false))
        }
        recreateGate()
        compose.runOnIdle {
            registry.dispatchResult(registry.enable.single(), ActivityResult(Activity.RESULT_OK, null))
        }
        compose.runOnIdle {
            assertEquals(0, enabled)
            observer.update(original)
        }
        compose.runOnIdle {
            assertEquals(1, enabled)
            enable.value = enable.value.nextAt(router, original.id)
        }
        compose.runOnIdle {
            observer.update(covering)
            observer.update(original)
            registry.dispatchResult(registry.enable.last(), ActivityResult(Activity.RESULT_OK, null))
        }
        compose.runOnIdle {
            assertEquals(2, registry.enable.size)
            assertEquals(1, enabled)
        }
    }

    @Test
    fun walletHostRemountReconcilesPermissionsWithAReplacementRegistration() {
        showGate(original)
        val originalCode = compose.runOnIdle { registry.permissions.single() }
        unmountWalletHost()
        compose.runOnIdle {
            registry.dispatchResult(originalCode, mapOf(Manifest.permission.BLUETOOTH_SCAN to false))
        }
        remountWalletHost()
        compose.runOnIdle {
            assertEquals(2, registry.permissions.size)
            val newCode = registry.permissions.last()
            assertNotEquals(originalCode, newCode)
            assertEquals(0, denials)
            registry.dispatchResult(newCode, mapOf(Manifest.permission.BLUETOOTH_SCAN to false))
        }
        compose.runOnIdle { assertEquals(1, denials) }
    }

    @Test
    fun walletHostRemountAllowsFreshBluetoothEnableAndIgnoresTheOldAnswer() {
        showGate(original, granted = true)
        compose.runOnIdle { enable.value = enable.value.nextAt(router, original.id) }
        val originalCode = compose.runOnIdle { registry.enable.single() }
        unmountWalletHost()
        remountWalletHost()
        compose.runOnIdle {
            assertEquals(1, registry.enable.size)
            enable.value = enable.value.nextAt(router, original.id)
        }
        compose.runOnIdle {
            assertEquals(2, registry.enable.size)
            val newCode = registry.enable.last()
            assertNotEquals(originalCode, newCode)
            registry.dispatchResult(originalCode, ActivityResult(Activity.RESULT_CANCELED, null))
        }
        compose.runOnIdle {
            assertEquals(0, enableDeclined)
            assertEquals(0, enabled)
            val newCode = registry.enable.last()
            registry.dispatchResult(newCode, ActivityResult(Activity.RESULT_OK, null))
        }
        compose.runOnIdle { assertEquals(1, enabled) }
    }

    private fun showGate(entry: ActiveNavigationEntry, granted: Boolean = false) {
        val application = shadowOf(RuntimeEnvironment.getApplication())
        val permissions = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        if (granted) application.grantPermissions(*permissions) else application.denyPermissions(*permissions)
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        observer.update(entry)
        restoration.setContent {
            if (gateMounted.value) CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                LedgerBluetoothPermissionGate(
                    sourceEntryId = original.id,
                    prompts = prompts,
                    canUsePrompt = { allowed },
                    permissionRequest = permission.value,
                    enableBluetoothRequest = enable.value,
                    onPermissionsGranted = { grants += 1 },
                    onPermissionsDenied = { denials += 1 },
                    onBluetoothEnabled = { enabled += 1 },
                    onBluetoothEnableDeclined = { enableDeclined += 1 },
                    navigationRouter = router,
                )
            }
        }
    }

    private fun unmountWalletHost() {
        compose.runOnIdle {
            observer.close()
            gateMounted.value = false
        }
        compose.waitForIdle()
    }

    private fun remountWalletHost() {
        compose.runOnIdle {
            observer = router.registerEntryObserver()
            observer.update(original)
            gateMounted.value = true
        }
    }

    private fun recreateGate() {
        compose.runOnIdle { observer.closeForConfigurationChange() }
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle {
            observer = router.registerEntryObserver()
            observer.update(original.copy(hostResumed = false))
        }
    }

    private class RecordingRegistry : ActivityResultRegistry() {
        val permissions = mutableListOf<Int>()
        val enable = mutableListOf<Int>()

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            when (contract) {
                is ActivityResultContracts.RequestMultiplePermissions -> permissions += requestCode
                is ActivityResultContracts.StartActivityForResult -> {
                    assertEquals(BluetoothAdapter.ACTION_REQUEST_ENABLE, (input as Intent).action)
                    enable += requestCode
                }
                else -> error("Unexpected Ledger activity result contract")
            }
        }
    }
}
