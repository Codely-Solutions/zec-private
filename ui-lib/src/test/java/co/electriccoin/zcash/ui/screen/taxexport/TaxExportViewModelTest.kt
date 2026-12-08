package co.electriccoin.zcash.ui.screen.taxexport

import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.ZcashNetwork
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.DistributionDimension
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.GetVersionInfoProvider
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException
import co.electriccoin.zcash.ui.common.repository.ReceiveTransaction
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.common.usecase.ExportTaxUseCase
import co.electriccoin.zcash.ui.common.usecase.testExportAuthorization
import co.electriccoin.zcash.ui.common.usecase.testExportForeground
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.util.FileShareUtil
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaxExportViewModelTest {
    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun downloadSharesTheSelectedAccountCsvBeforeReturning() = runTest {
        assertDownloadSharesCsv(Change.NONE)
    }

    @Test
    fun downloadCannotOpenChooserAfterRelock() = runTest { assertDownloadSharesCsv(Change.LOCK) }

    @Test
    fun unlockingAgainDoesNotAuthorizeTheOldDownload() = runTest { assertDownloadSharesCsv(Change.REUNLOCK) }

    @Test
    fun changingAccountsRefusesTheStagedDownload() = runTest { assertDownloadSharesCsv(Change.ACCOUNT) }

    @Test
    fun walletResetRefusesTheStagedDownload() = runTest { assertDownloadSharesCsv(Change.RESET) }

    @Test
    fun revokingTheGrantAfterStagingDeletesTheFileWithoutOpeningTheChooser() = runTest {
        assertDownloadSharesCsv(Change.HANDOFF)
    }

    @Test
    fun historyAndFilenameKeepTheSameUtcYearWhenTheReadCrossesNewYear() = runTest {
        assertDownloadSharesCsv(Change.YEAR_ROLLOVER)
    }

    @Test
    fun oldDownloadCannotOpenCredentialsAfterTheExportVisitChanges() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val owner = EditAccountFixtures.zodl()
        val accounts = mockk<AccountDataSource> {
            every { selectedAccount } returns MutableStateFlow(owner)
        }
        val entry = ActiveNavigationEntry("tax", null)
        val entries = MutableStateFlow<ActiveNavigationEntry?>(entry)
        val router = mockk<NavigationRouter> { every { activeEntry } returns entries }
        val biometrics = mockk<BiometricRepository> {
            coEvery { requestBiometrics(any()) } throws BiometricsCancelledException()
        }
        val export = ExportTaxUseCase(
            mockk(), accounts, mockk(), context, router, mockk(), biometrics,
            testExportAuthorization(), testExportForeground(),
        )
        val vm = TaxExportViewModel(
            GetSelectedWalletAccountUseCase(accounts), export, router, AppAccessSession().apply { unlock() },
            WalletWriteAccess(), sourceEntryId = entry.id,
        )
        backgroundScope.launch { vm.state.collect {} }
        try {
            runCurrent()
            val oldScreen = vm.state.value
            assertTrue(oldScreen.exportButton.isEnabled)
            entries.value = entry.copy(hostResumed = false, foregroundActivation = 1)
            entries.value = entry.copy(foregroundActivation = 2)
            runCurrent()

            oldScreen.exportButton.onClick()
            oldScreen.onBack()
            runCurrent()
            verify(exactly = 0) { router.custom(any()) }
            coVerify(exactly = 0) { biometrics.requestBiometrics(any()) }

            val covered = vm.state.value.exportButton
            entries.value = ActiveNavigationEntry("settings", null, routeActivation = 1, foregroundActivation = 3)
            entries.value = entry.copy(routeActivation = 2, foregroundActivation = 4)
            runCurrent()
            covered.onClick()
            runCurrent()
            coVerify(exactly = 0) { biometrics.requestBiometrics(any()) }

            vm.state.value.exportButton.onClick()
            runCurrent()
            coVerify(exactly = 1) { biometrics.requestBiometrics(any()) }
            assertNull(shadowOf(context).nextStartedActivity)
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    private enum class Change { NONE, LOCK, REUNLOCK, ACCOUNT, RESET, HANDOFF, YEAR_ROLLOVER }

    private suspend fun TestScope.assertDownloadSharesCsv(change: Change) {
        val application = RuntimeEnvironment.getApplication()
        val authority = FileShareUtil.ZASHI_INTERNAL_DATA_FOSS_AUTHORITY_DEBUG
        val year = 2025
        val now = AtomicReference(Instant.parse("2026-12-31T23:59:59Z"))
        val name = "Keystone_Transaction_History_$year.csv"
        lateinit var output: File
        val uri = Uri.parse("content://$authority/tax_exports/$name")
        val transaction = mockk<ReceiveTransaction.Success> {
            every { timestamp } returns Instant.parse("$year-06-15T12:00:00Z")
            every { amount } returns Zatoshi(125_000_000)
        }
        val nextYear = mockk<ReceiveTransaction.Success> {
            every { timestamp } returns Instant.parse("2026-01-01T00:00:00Z")
            every { amount } returns Zatoshi(100_000_000)
        }
        val selection = MutableStateFlow<WalletAccount?>(EditAccountFixtures.zodl())
        val accountDataSource = mockk<AccountDataSource> {
            every { selectedAccount } returns selection
            coEvery { getSelectedAccount() } coAnswers { requireNotNull(selection.value) }
        }
        val appAccessSession = AppAccessSession().apply { unlock() }
        val walletWriteAccess = WalletWriteAccess()
        val readStarted = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val repository = mockk<TransactionRepository> {
            coEvery { getTransactions(any()) } coAnswers {
                readStarted.complete(Unit)
                releaseRead.await()
                listOf(transaction, nextYear)
            }
        }
        val version = mockk<VersionInfo> {
            every { network } returns ZcashNetwork.Mainnet
            every { distribution } returns DistributionDimension.FOSS
            every { isDebuggable } returns true
        }
        val navigation = mockk<NavigationRouter>()
        val launchedOnBack = CompletableDeferred<Intent?>()
        every { navigation.back() } answers {
            launchedOnBack.complete(shadowOf(application).nextStartedActivity)
        }
        val export = ExportTaxUseCase(
            repository,
            accountDataSource,
            mockk<GetVersionInfoProvider> { every { this@mockk() } returns version },
            application,
            navigation,
            mockk(),
            mockk(relaxed = true),
            testExportAuthorization(),
            testExportForeground(),
        )
        export.clock = mockk<Clock> {
            every { zone } returns ZoneOffset.UTC
            every { instant() } answers { now.get() }
        }
        val scheduled = mutableListOf<File>()
        export.scheduleCleanup = {
            assertTrue(it.listFiles().orEmpty().isEmpty())
            scheduled.add(it)
        }
        val vm = TaxExportViewModel(
            GetSelectedWalletAccountUseCase(accountDataSource), export, navigation, appAccessSession, walletWriteAccess
        )
        val subscription = backgroundScope.launch { vm.state.collect {} }

        // FileProvider matches Android paths using '/', while Robolectric uses the host file system.
        mockkStatic(FileProvider::class)
        try {
            every { FileProvider.getUriForFile(application, authority, any()) } answers {
                output = thirdArg()
                if (change == Change.HANDOFF) {
                    assertTrue(output.length() > 0)
                    appAccessSession.lock()
                    appAccessSession.unlock()
                }
                uri
            }
            runCurrent()
            assertEquals(stringRes(R.string.taxExport_desc, stringRes(R.string.accounts_zashi)), vm.state.value.text)
            selection.value = EditAccountFixtures.keystone(isSelected = true)
            runCurrent()
            val screen = vm.state.value
            assertEquals(
                application.getString(R.string.taxExport_desc, application.getString(R.string.accounts_keystone)),
                screen.text.getString(application),
            )
            assertEquals(stringRes(R.string.taxExport_download), screen.exportButton.text)
            assertNull(shadowOf(application).nextStartedActivity)
            screen.exportButton.onClick()

            readStarted.await()
            runCurrent()
            when (change) {
                Change.NONE, Change.HANDOFF -> Unit
                Change.LOCK -> appAccessSession.lock()
                Change.REUNLOCK -> {
                    appAccessSession.lock()
                    appAccessSession.unlock()
                }
                Change.ACCOUNT -> selection.value = EditAccountFixtures.zodl()
                Change.RESET -> walletWriteAccess.beginReset()
                Change.YEAR_ROLLOVER -> now.set(Instant.parse("2027-01-01T00:00:00Z"))
            }
            releaseRead.complete(Unit)
            if (change != Change.NONE && change != Change.YEAR_ROLLOVER) {
                vm.state.first { !it.exportButton.isLoading }
                assertNull(shadowOf(application).nextStartedActivity)
                verify(exactly = 0) { navigation.back() }
                assertTrue(File(application.cacheDir, "tax_exports").listFiles().orEmpty().isEmpty())
                if (change == Change.HANDOFF) assertEquals(listOf(output.parentFile), scheduled)
                return
            }
            val chooser = assertNotNull(launchedOnBack.await())
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            assertEquals(
                application.getString(R.string.taxExport_taxFile),
                chooser.getCharSequenceExtra(Intent.EXTRA_TITLE),
            )
            val shared = assertNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
            assertEquals(Intent.ACTION_SEND, shared.action)
            assertEquals(FileShareUtil.ZASHI_INTERNAL_DATA_MIME_TYPE, shared.type)
            assertTrue(shared.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals(uri, shared.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            assertEquals(uri, shared.clipData?.getItemAt(0)?.uri)
            assertEquals(listOf("06/15/$year 12:00:00,1.25,ZEC,,,,,"), output.readLines().drop(1))
            assertEquals(name, output.name)
            assertEquals(listOf(output.parentFile), scheduled)
            output.parentFile?.deleteRecursively()
            verify(exactly = 1) { FileProvider.getUriForFile(application, authority, output) }
            verify(exactly = 1) { navigation.back() }
        } finally {
            subscription.cancel()
            vm.viewModelScope.cancel()
            unmockkStatic(FileProvider::class)
        }
    }
}
