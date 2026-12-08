package co.electriccoin.zcash.ui.common.usecase

import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationRouterImpl
import co.electriccoin.zcash.ui.PendingNavigation
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProvider
import co.electriccoin.zcash.ui.common.provider.WalletActionAccess
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException
import co.electriccoin.zcash.ui.screen.exportdata.dismissPrivateDataExport
import co.electriccoin.zcash.ui.screen.exportdata.sharePrivateDataFromVisit
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExportPrivateDataUseCaseTest {
    @Test
    fun onlyTheDisplayedVisitCanShareAndQueueTheChooserReturn() = runTest {
        val original = ActiveNavigationEntry("diagnostics", null)
        val entries = MutableStateFlow<ActiveNavigationEntry?>(original)
        val pending = PendingNavigation()
        val router = mockk<NavigationRouter> {
            every { activeEntry } returns entries
            every { pendingNavigation } returns pending
        }
        val current = original.copy(routeActivation = 1, foregroundActivation = 1)
        entries.value = current
        sharePrivateDataFromVisit(router, original) { error("Old confirmation must not start sharing") }
        assertTrue(pending.commands.value.isEmpty())

        sharePrivateDataFromVisit(router, current) {
            entries.value = current.copy(hostResumed = false, foregroundActivation = 2)
            true
        }
        val back = checkNotNull(pending.commands.value[current.id])
        entries.value = current.copy(foregroundActivation = 3)
        assertTrue(back.isStillAllowed())
        entries.value = current.copy(routeActivation = 2, foregroundActivation = 4)
        assertFalse(back.isStillAllowed())
        val freshShare = backgroundScope.launch { kotlinx.coroutines.awaitCancellation() }
        assertFalse(dismissPrivateDataExport(freshShare, router, current))
        assertTrue(freshShare.isActive)
    }

    @Test
    fun unresolvedViewOnlyOrChangedAccountCannotReadTheDatabase() = runTest {
        val access = AppAccessSession().also { it.unlock() }
        val accounts = MutableStateFlow<List<WalletAccount>?>(null)
        val biometrics = mockk<BiometricRepository>()
        val source = accountSource(accounts)
        val export = ExportPrivateDataUseCase(
            RuntimeEnvironment.getApplication(), biometrics, WalletActionAccess(access, WalletWriteAccess(), source),
            source, NavigationRouterImpl(), foregroundProvider(),
        )

        assertFalse(export { error("No database read before account hydration") })
        accounts.value = listOf(account(1, spendable = false))
        assertFalse(export { error("No database read for a view-only account") })
        coVerify(exactly = 0) { biometrics.requestBiometrics(any()) }

        accounts.value = listOf(account(1))
        coEvery { biometrics.requestBiometrics(any()) } answers { accounts.value = listOf(account(2)) }
        assertFalse(export { error("No database read after the approved account changes") })
        coVerify(exactly = 1) { biometrics.requestBiometrics(any()) }
    }

    @Test
    fun restoredExportRequiresNewApprovalAndRechecksThatGrantAtTheChooser() = runTest {
        val application = RuntimeEnvironment.getApplication()
        val access = AppAccessSession()
        val wallet = WalletWriteAccess()
        val biometrics = mockk<BiometricRepository>()
        val accounts = MutableStateFlow<List<WalletAccount>?>(listOf(account(1)))
        val accountSource = accountSource(accounts)
        val router = NavigationRouterImpl()
        val observer = router.registerEntryObserver()
        val entry = ActiveNavigationEntry("export", null)
        observer.update(entry)
        val export = ExportPrivateDataUseCase(
            application, biometrics, WalletActionAccess(access, wallet, accountSource), accountSource,
            router, foregroundProvider(),
        )
        val source = File(application.cacheDir, "synthetic.db").apply { writeText("synthetic diagnostics") }
        var staged: File? = null
        export.scheduleCleanup = {
            assertFalse(it.exists())
            staged = it
        }
        assertFalse(export { error("No database read without an app grant") })
        coVerify(exactly = 0) { biometrics.requestBiometrics(any()) }
        access.unlock()
        coEvery { biometrics.requestBiometrics(any()) } throws BiometricsCancelledException()
        assertFalse(export { error("No database read without export-specific approval") })
        assertNull(staged)

        coEvery { biometrics.requestBiometrics(any()) } returns Unit
        mockkStatic(FileProvider::class)
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            every { FileProvider.getUriForFile(application, any(), any()) } answers {
                assertEquals(source.readText(), thirdArg<File>().readText())
                access.lock()
                access.unlock()
                Uri.parse("content://synthetic/export")
            }
            assertFalse(export { source })
            assertFalse(checkNotNull(staged).exists())
            assertNull(shadowOf(application).nextStartedActivity)

            every { FileProvider.getUriForFile(application, any(), any()) } answers {
                runBlocking { wallet.beginReset() }
                Uri.parse("content://synthetic/export")
            }
            assertFalse(export { source })
            assertFalse(checkNotNull(staged).exists())
            assertNull(shadowOf(application).nextStartedActivity)
            wallet.finishReset()
            wallet.replaceWallet {}

            every { FileProvider.getUriForFile(application, any(), any()) } answers {
                accounts.value = listOf(account(1, spendable = false))
                Uri.parse("content://synthetic/export")
            }
            assertFalse(export { source })
            assertFalse(checkNotNull(staged).exists())
            assertNull(shadowOf(application).nextStartedActivity)
            accounts.value = listOf(account(1))

            every { FileProvider.getUriForFile(application, any(), any()) } answers {
                observer.update(ActiveNavigationEntry("another-screen", null))
                Uri.parse("content://synthetic/export")
            }
            assertFalse(export(entry.id) { source })
            assertFalse(checkNotNull(staged).exists())
            assertNull(shadowOf(application).nextStartedActivity)

            observer.update(entry)
            every { FileProvider.getUriForFile(application, any(), any()) } answers {
                observer.update(entry.copy(hostResumed = false))
                Uri.parse("content://synthetic/export")
            }
            assertFalse(export(entry.id) { source })
            assertEquals(entry.id, router.activeEntry.value?.id)
            assertFalse(checkNotNull(staged).exists())
            assertNull(shadowOf(application).nextStartedActivity)

            every { FileProvider.getUriForFile(application, any(), any()) } returns
                Uri.parse("content://synthetic/export")
            observer.update(entry)
            assertTrue(export(entry.id) { source })
            assertEquals(source.readText(), checkNotNull(staged).readText())
            assertEquals(Intent.ACTION_CHOOSER, shadowOf(application).nextStartedActivity.action)
            val handedOff = checkNotNull(staged)

            every { FileProvider.getUriForFile(application, any(), any()) } answers {
                observer.update(entry.copy(hostResumed = false))
                Uri.parse("content://synthetic/export-successor")
            }
            assertFalse(export(entry.id) { source })
            assertFalse(checkNotNull(staged).exists())
            assertEquals(source.readText(), handedOff.readText())
            assertNull(shadowOf(application).nextStartedActivity)
            observer.update(entry)
            every { FileProvider.getUriForFile(application, any(), any()) } answers {
                observer.update(entry.copy(hostResumed = false))
                observer.update(entry)
                Uri.parse("content://synthetic/export-returned-host")
            }
            assertFalse(export(entry.id) { source })
            assertFalse(checkNotNull(staged).exists())
            assertNull(shadowOf(application).nextStartedActivity)
            coVerify(exactly = 9) { biometrics.requestBiometrics(any()) }
        } finally {
            observer.close()
            unmockkStatic(FileProvider::class)
            Dispatchers.resetMain()
        }
    }

    @Test
    fun queuedBackCancelsTheStagedExportBeforeTheChooser() = runTest {
        val application = RuntimeEnvironment.getApplication()
        val accounts = accountSource(MutableStateFlow(listOf(account(1))))
        val access = AppAccessSession().apply { unlock() }
        val router = NavigationRouterImpl()
        val observer = router.registerEntryObserver()
        val entry = ActiveNavigationEntry("export", null)
        observer.update(entry)
        val biometrics = mockk<BiometricRepository> { coEvery { requestBiometrics(any()) } returns Unit }
        val export = ExportPrivateDataUseCase(
            application, biometrics, WalletActionAccess(access, WalletWriteAccess(), accounts),
            accounts, router, foregroundProvider(),
        )
        val source = File(application.cacheDir, "synthetic-dismissal.db").apply { writeText("synthetic diagnostics") }
        val origin = checkNotNull(router.activeEntry.value)
        var staged: File? = null
        export.scheduleCleanup = { staged = it }
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        mockkStatic(FileProvider::class)
        Dispatchers.setMain(dispatcher)
        try {
            val pending = scope.async(start = CoroutineStart.LAZY) { export(entry.id) { source } }
            every { FileProvider.getUriForFile(application, any(), any()) } answers {
                assertTrue(checkNotNull(staged).exists())
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    dismissPrivateDataExport(pending, router, origin)
                }
                Uri.parse("content://synthetic/export")
            }
            pending.start()
            pending.join()

            assertTrue(pending.isCancelled)
            assertTrue(scope.isActive)
            assertEquals(entry.id, router.activeEntry.value?.id)
            assertFalse(checkNotNull(staged).exists())
            assertNull(shadowOf(application).nextStartedActivity)
        } finally {
            scope.cancel()
            observer.close()
            Dispatchers.resetMain()
            unmockkStatic(FileProvider::class)
        }
    }

    @Test
    fun accountVerificationCannotOpenAuthenticationOverAPausedHost() = runTest {
        val resumed = ActiveNavigationEntry("export", null)
        val entry = MutableStateFlow<ActiveNavigationEntry?>(resumed)
        val router = mockk<NavigationRouter> { every { activeEntry } returns entry }
        val biometrics = mockk<BiometricRepository>()
        val captureGate = CompletableDeferred<() -> Boolean>()
        val actionAccess = mockk<WalletActionAccess> {
            coEvery { capture(any<WalletAccount>()) } coAnswers { captureGate.await() }
        }
        val accounts = accountSource(MutableStateFlow(listOf(account(1))))
        val export = ExportPrivateDataUseCase(
            RuntimeEnvironment.getApplication(), biometrics, actionAccess, accounts, router, foregroundProvider(),
        )

        val pending = async { export(resumed.id) { error("Paused export must not read its source") } }
        runCurrent()
        assertFalse(pending.isCompleted)
        entry.value = resumed.copy(hostResumed = false)
        captureGate.complete { true }

        assertFalse(pending.await())
        coVerify(exactly = 0) { biometrics.requestBiometrics(any()) }
    }

    @Test
    fun aCredentialResultCannotAuthorizeABackStackRoundTrip() = runTest {
        val router = NavigationRouterImpl()
        val observer = router.registerEntryObserver()
        val original = ActiveNavigationEntry("export", null)
        observer.update(original)
        val accounts = accountSource(MutableStateFlow(listOf(account(1))))
        val access = AppAccessSession().also { it.unlock() }
        val biometricStarted = CompletableDeferred<Unit>()
        val biometricResult = CompletableDeferred<Unit>()
        val biometrics = mockk<BiometricRepository> {
            coEvery { requestBiometrics(any()) } coAnswers {
                biometricStarted.complete(Unit)
                biometricResult.await()
            }
        }
        val export = ExportPrivateDataUseCase(
            RuntimeEnvironment.getApplication(), biometrics, WalletActionAccess(access, WalletWriteAccess(), accounts),
            accounts, router, foregroundProvider(),
        )
        try {
            val pending = async { export(original.id) { error("The original visit ended before export approval") } }
            biometricStarted.await()
            observer.update(ActiveNavigationEntry("other", null))
            observer.update(original)
            biometricResult.complete(Unit)
            assertFalse(pending.await())
        } finally {
            observer.close()
        }
    }

    @Test
    fun exportWaitsForBiometricReturnAndDropsRevokedOrBackgroundedWork() = runTest {
        val application = RuntimeEnvironment.getApplication()
        val access = AppAccessSession().also { it.unlock() }
        val selectionVersion = MutableStateFlow(0)
        val accounts = accountSource(MutableStateFlow(listOf(account(1))), selectionVersion)
        val appForeground = MutableStateFlow(true)
        val router = NavigationRouterImpl()
        val observer = router.registerEntryObserver()
        val entry = ActiveNavigationEntry("export", null)
        val biometrics = mockk<BiometricRepository> {
            coEvery { requestBiometrics(any()) } answers { observer.update(entry.copy(hostResumed = false)) }
        }
        val export = ExportPrivateDataUseCase(
            application, biometrics, WalletActionAccess(access, WalletWriteAccess(), accounts), accounts,
            router, foregroundProvider(appForeground),
        )
        var sourceReads = 0
        val source = File(application.cacheDir, "biometric-return-fixture.db").apply { writeText("synthetic") }
        export.scheduleCleanup = {}
        mockkStatic(FileProvider::class)
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            every { FileProvider.getUriForFile(application, any(), any()) } returns
                Uri.parse("content://synthetic/biometric-return")
            observer.update(entry)
            val matching = async { export(entry.id) { sourceReads++; source } }
            runCurrent()
            assertFalse(matching.isCompleted)
            assertEquals(0, sourceReads)
            observer.update(entry)
            assertTrue(matching.await())
            assertEquals(Intent.ACTION_CHOOSER, shadowOf(application).nextStartedActivity.action)

            val revoked = async { export(entry.id) { error("Selection change must stop staging") } }
            runCurrent()
            selectionVersion.value++
            assertFalse(revoked.await())
            observer.update(entry)

            val departed = async { export(entry.id) { error("Backgrounding must stop staging") } }
            runCurrent()
            appForeground.value = false
            assertFalse(departed.await())
            assertNull(shadowOf(application).nextStartedActivity)
        } finally {
            source.delete()
            observer.close()
            unmockkStatic(FileProvider::class)
            Dispatchers.resetMain()
        }
    }

    private fun accountSource(
        accounts: MutableStateFlow<List<WalletAccount>?>,
        selectionVersion: MutableStateFlow<Int> = MutableStateFlow(0),
    ) = mockk<AccountDataSource> {
        every { allAccounts } returns accounts
        every { signingAuthorityChanges } returns selectionVersion.map { Unit }
        coEvery { confirmSelection(any()) } answers {
            val version = selectionVersion.value
            ConfirmedAccountSelection({ selectionVersion.value == version }, { true })
        }
    }

    private fun foregroundProvider(foreground: MutableStateFlow<Boolean> = MutableStateFlow(true)) =
        mockk<ApplicationStateProvider> { every { isInForeground } returns foreground }

    private fun account(id: Byte, spendable: Boolean = true) =
        mockk<WalletAccount> {
            every { isSelected } returns true
            every { isSpendable } returns spendable
            every { sdkAccount } returns Account.new(AccountUuid.new(ByteArray(16) { id }))
        }
}
