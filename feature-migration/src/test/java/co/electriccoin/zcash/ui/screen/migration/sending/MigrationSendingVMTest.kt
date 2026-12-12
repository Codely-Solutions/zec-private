package co.electriccoin.zcash.ui.screen.migration.sending

import kotlinx.coroutines.cancel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.common.usecase.fixtureSubmissionTransport
import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.MigrationAdvanceResult
import cash.z.ecc.android.sdk.MigrationAdvanceStep
import cash.z.ecc.android.sdk.MigrationBlocker
import cash.z.ecc.android.sdk.MigrationNextAction
import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.MigrationTransferStates
import cash.z.ecc.android.sdk.NetworkPrivacyOptions
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.TransferAttemptOutcome
import cash.z.ecc.android.sdk.TransferResult
import cash.z.ecc.android.sdk.fixture.AccountFixture
import cash.z.ecc.android.sdk.model.TransactionId
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.BaseNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.LceError
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.IsMigrationTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.model.migration.MigrationBroadcastRecovery
import co.electriccoin.zcash.ui.common.model.migration.MigrationRecoveryTransfer
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.common.provider.migrationRecoveryStorage
import co.electriccoin.zcash.ui.common.repository.MigrationSendAuthorization
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationSnapshotUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.ScheduleNextMigrationWindowUseCase
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.screen.migration.progress.MigrationProgressArgs
import co.electriccoin.zcash.ui.screen.migration.success.MigrationSuccessArgs
import co.electriccoin.zcash.ui.screen.migration.torfailure.MigrationTorFailureArgs
import co.electriccoin.zcash.work.MigrationBroadcastJournal
import co.electriccoin.zcash.work.MigrationDriveOnce
import co.electriccoin.zcash.work.MigrationScheduler
import co.electriccoin.zcash.work.REARM_FLOOR
import io.mockk.Called
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.io.IOException
import java.util.UUID
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import co.electriccoin.zcash.ui.design.R as DesignR

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationSendingVMTest : MigrationSendingFixture() {
    @Test
    fun invalidNoteShowsRetryableFailureSheetWithMappedMessage() =
        runTest {
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
            coEvery { sdk.executeNextPendingTransfer(any(), any()) } returns
                TransferAttemptOutcome.Executed(TransferResult.InvalidNote)
            val router = FakeNavigationRouter()
            val vm = vm(sdk = sdk, router = router)
            val collectJob = launch { vm.state.collect {} }

            advanceUntilIdle()

            val sheet = assertNotNull(vm.state.value.content?.failureSheet)
            collectJob.cancel()
            assertEquals(
                DesignR.string.migrationFailureMessage_invalidNote,
                assertIs<StringResource.ByResource>(sheet.message).resource,
            )
            assertNotNull(sheet.onRetry)
        }

    @Test
    fun persistentNothingDueRetriesThenShowsNotReadySheet() =
        runTest {
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
            coEvery { sdk.executeNextPendingTransfer(any(), any()) } returns TransferAttemptOutcome.NothingDue
            val router = FakeNavigationRouter()
            val vm = vm(sdk = sdk, router = router)
            val collectJob = launch { vm.state.collect {} }

            advanceUntilIdle()

            coVerify(exactly = 3) { sdk.executeNextPendingTransfer(any(), any()) }
            assertEquals(
                DesignR.string.migrationSending_notReady,
                (
                    vm.state.value.content
                        ?.failureSheet
                        ?.message as? StringResource.ByResource
                )?.resource,
            )
            collectJob.cancel()
        }

    @Test
    fun persistentAwaitingProofRetriesThenShowsNotReadySheet() =
        runTest {
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
            coEvery { sdk.executeNextPendingTransfer(any(), any()) } returns
                TransferAttemptOutcome.AwaitingProof(1L)
            val router = FakeNavigationRouter()
            val vm = vm(sdk = sdk, router = router)
            val collectJob = launch { vm.state.collect {} }

            advanceUntilIdle()

            coVerify(exactly = 3) { sdk.executeNextPendingTransfer(any(), any()) }
            assertEquals(
                DesignR.string.migrationSending_notReady,
                (
                    vm.state.value.content
                        ?.failureSheet
                        ?.message as? StringResource.ByResource
                )?.resource,
            )
            collectJob.cancel()
        }

    @Test
    fun successReplacesSendingWithTheResult() =
        runTest {
            val txId = TransactionId.new("txid123".toByteArray())
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
            coEvery { sdk.executeNextPendingTransfer(any(), any()) } returns
                TransferAttemptOutcome.Executed(TransferResult.Success(txId))
            val router = FakeNavigationRouter()
            vm(sdk = sdk, router = router)

            advanceUntilIdle()

            assertEquals<List<Any>>(listOf(MigrationSuccessArgs(txId.txIdString())), router.replacedRoutes)
        }

    @Test
    fun acceptedNativeSubmissionSchedulesItsOwnerAfterTheSendingScreenCloses() = runTest {
        val entered = CompletableDeferred<Unit>()
        val nativeResult = CompletableDeferred<TransferAttemptOutcome>()
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { executeNextPendingTransfer(any(), any()) } coAnswers {
                entered.complete(Unit)
                nativeResult.await()
            }
        }
        val scheduler = mockk<ScheduleNextMigrationWindowUseCase>(relaxed = true)
        val vm = vm(sdk = sdk, router = FakeNavigationRouter(), scheduleNextMigrationWindow = scheduler)
        entered.await()
        vm.viewModelScope.cancel()
        nativeResult.complete(TransferAttemptOutcome.Executed(
            TransferResult.Success(TransactionId.new("accepted-on-close".toByteArray()))
        ))
        advanceUntilIdle()

        coVerify(exactly = 1) { scheduler("fixture-owner", sdk) }
        coVerify(exactly = 1) { sdk.executeNextPendingTransfer(any(), any()) }
    }

    @Test
    fun anUnreadableFollowUpKeepsTheAcceptedTransactionAndAnOwnedWake() = runTest {
        val txId = TransactionId.new("accepted-transaction".toByteArray())
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { executeNextPendingTransfer(any(), any()) } returns
                TransferAttemptOutcome.Executed(TransferResult.Success(txId))
        }
        val snapshots = mockk<GetMigrationSnapshotUseCase> {
            coEvery { read(sdk) } throws IllegalStateException("synthetic snapshot failure")
        }
        val scheduler = mockk<MigrationScheduler>(relaxed = true)
        val schedule = ScheduleNextMigrationWindowUseCase(snapshots, scheduler)
        val router = FakeNavigationRouter()
        val vm = vm(
            sdk = sdk,
            router = router,
            scheduleNextMigrationWindow = schedule,
        )
        val collectJob = launch { vm.state.collect {} }
        advanceUntilIdle()

        assertEquals<List<Any>>(listOf(MigrationSuccessArgs(txId.txIdString())), router.replacedRoutes)
        assertEquals(null, vm.state.value.error)
        coVerifyOrder {
            scheduler.scheduleSuccessorAndAwait("fixture-owner", REARM_FLOOR, any(), afterManualSubmission = true)
            snapshots.read(sdk)
        }
        coVerify(exactly = 1) { sdk.executeNextPendingTransfer(any(), any()) }
        collectJob.cancel()
    }

    @Test
    fun torDialogDismissalLeavesSendingClosable() = runTest {
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { executeNextPendingTransfer(any(), any()) } returns
                TransferAttemptOutcome.Executed(TransferResult.NetworkError(retryable = false, isTorFailure = true))
        }
        val router = FakeNavigationRouter()
        val vm = vm(sdk = sdk, router = router, useTor = true)
        val collectJob = launch { vm.state.collect {} }
        advanceUntilIdle()

        val sheet = assertIs<MigrationTorFailureArgs>(router.forwardedRoutes.single())
        assertEquals("fixture-owner", sheet.accountKeyId)
        assertTrue(vm.state.value.content?.canGoBack == true)
        vm.onBack()
        assertEquals(1, router.backCount)
        coVerify(exactly = 1) { sdk.executeNextPendingTransfer(NetworkPrivacyOptions(useTor = true), true) }
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(NetworkPrivacyOptions(useTor = false), any()) }
        collectJob.cancel()
    }

    @Test
    fun aMigrationConfiguredForTheDirectRouteKeepsItsRoute() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        coEvery { sdk.executeNextPendingTransfer(any(), any()) } returns
            TransferAttemptOutcome.Executed(TransferResult.Success(TransactionId.new(ByteArray(32))))

        vm(sdk = sdk, router = FakeNavigationRouter(), useTor = false)
        runCurrent()

        coVerify(exactly = 1) { sdk.executeNextPendingTransfer(NetworkPrivacyOptions(useTor = false), true) }
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(NetworkPrivacyOptions(useTor = true), any()) }
    }

    @Test
    fun sendIsTriggeredAutomaticallyOnConstructionWithoutAnExternalCall() =
        runTest {
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
            coEvery { sdk.executeNextPendingTransfer(any(), any()) } returns
                TransferAttemptOutcome.Executed(TransferResult.Success(TransactionId.new("txid456".toByteArray())))
            val router = FakeNavigationRouter()

            // No call to vm.send() anywhere in this test — construction alone must trigger it.
            vm(sdk = sdk, router = router)
            advanceUntilIdle()

            coVerify(exactly = 1) { sdk.executeNextPendingTransfer(any(), any()) }
        }

    @Test
    fun backNeverInterruptsAnActiveSend() =
        runTest {
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
            coEvery { sdk.executeNextPendingTransfer(any(), any()) } returns TransferAttemptOutcome.NothingDue
            val router = FakeNavigationRouter()
            val vm = vm(sdk = sdk, router = router)

            vm.onBack()

            assertEquals(0, router.backCount)
        }

    @Test
    fun stateOnBackIsNoopWhileSendingIsInProgress() =
        runTest {
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
            // A delay that never resolves within this test: keeps sendOnce() suspended mid-flight, so
            // the LCE stays loading and no failure sheet is ever shown, mirroring "actively sending".
            coEvery { sdk.executeNextPendingTransfer(any(), any()) } coAnswers {
                delay(Long.MAX_VALUE / 2)
                TransferAttemptOutcome.Executed(TransferResult.Success(TransactionId.new("txid".toByteArray())))
            }
            val router = FakeNavigationRouter()
            val vm = vm(sdk = sdk, router = router)
            val collectJob = launch { vm.state.collect {} }

            // Don't advanceUntilIdle() — that fast-forwards virtual time and would resolve the huge
            // delay above too, completing the send. runCurrent() only runs already-ready continuations
            // (registering the in-flight job and emitting the first combine() value) without advancing
            // the virtual clock.
            runCurrent()

            val content = vm.state.value.content
            assertTrue(content != null)
            assertTrue(content.failureSheet == null)
            assertTrue(!content.canGoBack)
            content.onBack()

            assertEquals(0, router.backCount)
            collectJob.cancel()
        }

    @Test
    fun stateOnBackNavigatesBackOnceFailureSheetIsShowing() =
        runTest {
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
            coEvery { sdk.executeNextPendingTransfer(any(), any()) } returns
                TransferAttemptOutcome.Executed(TransferResult.InvalidNote)
            val router = FakeNavigationRouter()
            val vm = vm(sdk = sdk, router = router)
            val collectJob = launch { vm.state.collect {} }

            advanceUntilIdle()

            assertTrue(
                vm.state.value.content
                    ?.failureSheet != null
            )
            vm.state.value.content
                ?.onBack
                ?.invoke()

            assertEquals(1, router.backCount)
            collectJob.cancel()
        }

    @Test
    fun aRestoredSendingRouteOffersLiveProgressWithoutRetryOrSdkEntry() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        val router = FakeNavigationRouter()
        router.activeEntry.value = ActiveNavigationEntry("send", "MigrationSending")
        val vm = vm(sdk, router, sourceEntryId = "send")
        val collectJob = launch { vm.state.collect {} }
        advanceUntilIdle()

        val failure = assertNotNull(vm.state.value.content?.failureSheet)
        assertEquals(
            DesignR.string.migrationSending_authorizationLost,
            (failure.message as? StringResource.ByResource)?.resource,
        )
        assertNull(failure.onRetry)
        coVerify(exactly = 0) { sdk.nextStep() }
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }

        failure.onDismiss()
        val result = router.stagedResults.single()
        assertEquals("send", result.sourceEntryId)
        assertEquals(
            NavigationCommand.ReplaceAll(listOf(MigrationProgressArgs("fixture-owner"))),
            result.buildCommand(),
        )
        collectJob.cancel()
    }

    @Test
    fun revokedAuthorizationDuringTransportReadKeepsRecoveryAndReturnsToReview() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        val router = FakeNavigationRouter().apply {
            activeEntry.value = ActiveNavigationEntry("send", "MigrationSending")
        }
        var permitted = true
        val authorization = MigrationSendAuthorization()
        val args = authorization.issue(MigrationSendingArgs("fixture-owner")) { permitted }
        val routeRead = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val pending = recoveryStorage()
        val vm = vm(
            sdk, router, pendingMigrationTorFailureStorageProvider = pending,
            args = args, sourceEntryId = "send", sendAuthorization = authorization,
            readTor = {
                routeRead.complete(Unit)
                releaseRead.await()
                true
            },
        )
        val collectJob = launch { vm.state.collect {} }
        routeRead.await()
        permitted = false
        releaseRead.complete(Unit)
        advanceUntilIdle()

        val failure = assertNotNull(vm.state.value.content?.failureSheet)
        assertEquals(
            DesignR.string.migrationSending_authorizationLost,
            (failure.message as? StringResource.ByResource)?.resource,
        )
        assertNull(failure.onRetry)
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
        coVerify(exactly = 0) { pending.store(any<String>(), any()) }
        failure.onDismiss()
        assertEquals(
            NavigationCommand.ReplaceAll(listOf(MigrationProgressArgs("fixture-owner"))),
            router.stagedResults.single().buildCommand(),
        )
        collectJob.cancel()
    }

    @Test
    fun revokedAuthorizationDuringSdkLookupTakesPrecedenceOverMissingSdk() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        val router = FakeNavigationRouter().apply {
            activeEntry.value = ActiveNavigationEntry("send", "MigrationSending")
        }
        var permitted = true
        val authorization = MigrationSendAuthorization()
        val (args, accounts) = recoveryOwner()
        val reviewed = authorization.issue(args, MigrationBroadcastRecovery.legacy) { permitted }
        val lookup = CompletableDeferred<Unit>()
        val releaseLookup = CompletableDeferred<Unit>()
        val vm = vm(
            sdk, router, args = reviewed, accounts = accounts,
            sourceEntryId = "send", sendAuthorization = authorization,
            lookupSdk = {
                lookup.complete(Unit)
                releaseLookup.await()
                null
            },
            readTor = { error("Revoked review must stop before reading transport") },
        )
        val collectJob = launch { vm.state.collect {} }
        lookup.await()
        permitted = false
        releaseLookup.complete(Unit)
        advanceUntilIdle()

        val failure = assertNotNull(vm.state.value.content?.failureSheet)
        assertEquals(
            DesignR.string.migrationSending_authorizationLost,
            (failure.message as? StringResource.ByResource)?.resource,
        )
        assertNull(failure.onRetry)
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
        collectJob.cancel()
    }

    @Test
    fun providerErrorAfterRevocationReturnsToReviewWithoutOfferingRetry() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        val router = FakeNavigationRouter().apply {
            activeEntry.value = ActiveNavigationEntry("send", "MigrationSending")
        }
        var permitted = true
        val authorization = MigrationSendAuthorization()
        val (args, accounts) = recoveryOwner()
        val reviewed = authorization.issue(args, MigrationBroadcastRecovery.legacy) { permitted }
        val pending = recoveryStorage()
        val vm = vm(
            sdk, router, args = reviewed, accounts = accounts, sourceEntryId = "send",
            sendAuthorization = authorization, pendingMigrationTorFailureStorageProvider = pending,
            readTor = {
                permitted = false
                throw IOException("Synthetic Tor preference read failure")
            },
        )
        val collectJob = launch { vm.state.collect {} }
        advanceUntilIdle()

        val failure = assertNotNull(vm.state.value.content?.failureSheet)
        assertNull(vm.state.value.error)
        assertNull(failure.onRetry)
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
        coVerify(exactly = 0) { pending.writeRecovery(any(), any()) }

        failure.onDismiss()
        assertEquals(
            NavigationCommand.ReplaceAll(listOf(MigrationProgressArgs(args.accountKeyId))),
            router.stagedResults.single().buildCommand(),
        )
        collectJob.cancel()
    }

    @Test
    fun aDisplayedPreparationErrorRetiresWhenTheGrantChanges() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        val router = FakeNavigationRouter().apply {
            activeEntry.value = ActiveNavigationEntry("send", "MigrationSending")
        }
        val changes = MutableSharedFlow<Unit>(replay = 1).apply { tryEmit(Unit) }
        var permitted = true
        val authorization = MigrationSendAuthorization()
        val args = authorization.issue(MigrationSendingArgs("fixture-owner"), changes = changes) { permitted }
        val vm = vm(
            sdk, router, args = args, sourceEntryId = "send", sendAuthorization = authorization,
            lookupSdk = { throw IOException("Synthetic SDK lookup failure") },
        )
        val collectJob = launch { vm.state.collect {} }
        advanceUntilIdle()
        assertNotNull(vm.state.value.error)

        permitted = false
        changes.emit(Unit)
        advanceUntilIdle()

        assertNull(vm.state.value.error)
        assertNull(assertNotNull(vm.state.value.content?.failureSheet).onRetry)
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
        collectJob.cancel()
    }

    @Test
    fun aCoveredSendingVisitStopsWaitingWhenItsGrantExpires() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        val changes = MutableSharedFlow<Unit>(replay = 1).apply { tryEmit(Unit) }
        var permitted = true
        val authorization = MigrationSendAuthorization()
        val args = authorization.issue(MigrationSendingArgs("fixture-owner"), changes = changes) { permitted }
        val router = FakeNavigationRouter().apply {
            activeEntry.value = ActiveNavigationEntry("cover", "AnotherRoute")
        }
        val vm = vm(
            sdk, router, args = args, sourceEntryId = "send", sendAuthorization = authorization,
            lookupSdk = { error("Covered Sending must not read the SDK") },
        )
        val collectJob = launch { vm.state.collect {} }
        runCurrent()
        assertTrue(vm.state.value.isLoading)

        permitted = false
        changes.emit(Unit)
        advanceUntilIdle()

        assertNull(vm.state.value.error)
        assertNull(assertNotNull(vm.state.value.content?.failureSheet).onRetry)
        collectJob.cancel()
    }

    @Test
    fun anErrorFromEnteredNativeCodeIsPreservedAfterGrantExpiry() = runTest {
        var permitted = true
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { executeNextPendingTransfer(any(), any()) } coAnswers {
                permitted = false
                throw IOException("Synthetic native failure after entry")
            }
        }
        val router = FakeNavigationRouter().apply {
            activeEntry.value = ActiveNavigationEntry("send", "MigrationSending")
        }
        val authorization = MigrationSendAuthorization()
        val args = authorization.issue(MigrationSendingArgs("fixture-owner")) { permitted }
        val pending = recoveryStorage()
        val vm = vm(
            sdk, router, args = args, sourceEntryId = "send", sendAuthorization = authorization,
            pendingMigrationTorFailureStorageProvider = pending,
        )
        val collectJob = launch { vm.state.collect {} }
        advanceUntilIdle()

        val unknown = assertIs<LceError.BottomSheet>(vm.state.value.error).state
        assertEquals(
            DesignR.string.migrationSending_statusUnknownTitle,
            assertIs<StringResource.ByResource>(unknown.title).resource,
        )
        assertEquals(
            DesignR.string.migration_common_progressTitle,
            assertIs<StringResource.ByResource>(unknown.primaryAction.text).resource,
        )
        assertNull(unknown.secondaryAction)
        assertNull(vm.state.value.content?.failureSheet)
        unknown.primaryAction.onClick()
        assertEquals(
            NavigationCommand.ReplaceAll(listOf(MigrationProgressArgs(args.accountKeyId))),
            router.stagedResults.single().buildCommand(),
        )
        coVerify(exactly = 1) { sdk.executeNextPendingTransfer(any(), any()) }
        coVerify(exactly = 0) { pending.writeRecovery(any(), any()) }
        collectJob.cancel()
    }

    @Test
    fun acceptedSubmissionRecordsTheOwnerBeforeNavigation() =
        runTest {
            val result = TransferAttemptOutcome.Executed(
                TransferResult.Success(TransactionId.new("txid789".toByteArray()))
            )
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
            coEvery { sdk.executeNextPendingTransfer(any(), any()) } returns result
            val router = FakeNavigationRouter()
            val drive = mockk<MigrationDriveOnce>(relaxed = true) {
                every { permitsForeground("fixture-owner") } returns true
                coEvery { rearmCompletionIfActive(any(), any(), any()) } returns Unit
                coEvery { verifyAcknowledgedBroadcast(sdk, result, null) } returns true
                coEvery { withExclusiveAccess<Any?>("fixture-owner", any()) } coAnswers {
                    secondArg<suspend () -> Any?>().invoke()
                }
            }

            vm(sdk = sdk, router = router, migrationDriveOnce = drive)
            advanceUntilIdle()

            coVerify(exactly = 1) { drive.recordCrossingOutcome("fixture-owner", result, recoveryResolved = true) }
        }

    @Test
    fun notReadyAfterMaxAttemptsAlsoClearsPendingTorFailureFlag() =
        runTest {
            // Regression: NotReady (AwaitingProof/NothingDue after retries) means no send was even
            // attempted, so it can't be a (renewed) Tor failure — a stale flag left set here would
            // keep re-triggering CheckMigrationRecoveryUseCase's app-open Sending redirect for a
            // transfer that was never going to attempt a network send in the first place.
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
            coEvery { sdk.executeNextPendingTransfer(any(), any()) } returns TransferAttemptOutcome.NothingDue
            val router = FakeNavigationRouter()
            val pendingTorFailure = mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true)

            vm(sdk = sdk, router = router, pendingMigrationTorFailureStorageProvider = pendingTorFailure)
            advanceUntilIdle()

            coVerify(exactly = 1) { pendingTorFailure.store("fixture-owner", false) }
        }

    @Test
    fun networkErrorDoesNotClearPendingTorFailureFlag() =
        runTest {
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
            coEvery { sdk.executeNextPendingTransfer(any(), any()) } returns
                TransferAttemptOutcome.Executed(TransferResult.NetworkError(retryable = false))
            val router = FakeNavigationRouter()
            val pendingTorFailure = mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true)

            vm(sdk = sdk, router = router, pendingMigrationTorFailureStorageProvider = pendingTorFailure)
            advanceUntilIdle()

            coVerify(exactly = 0) { pendingTorFailure.store(any<String>(), any()) }
        }

    @Test
    fun networkErrorWithIsTorFailureRoutesToTorFailureScreenEvenWhenLocalUseTorFlagIsFalse() =
        runTest {
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
            // isTorFailure=true, but the vm() helper's isMigrationTorEnabledStorageProvider mock
            // always returns false for the local useTor flag — proves routing now follows the
            // result's own signal, not the interactive-attempt's local Tor setting.
            coEvery { sdk.executeNextPendingTransfer(any(), any()) } returns
                TransferAttemptOutcome.Executed(TransferResult.NetworkError(retryable = false, isTorFailure = true))
            val router = FakeNavigationRouter()

            vm(sdk = sdk, router = router)
            advanceUntilIdle()

            val sheet = assertIs<MigrationTorFailureArgs>(router.forwardedRoutes.single())
            assertEquals("fixture-owner", sheet.accountKeyId)
            }

}

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationSendingRecoveryTest : MigrationSendingFixture() {
    @Test
    fun coveringSendingRetiresOldPreparationErrorActionsWithoutDiscardingTheError() = runTest {
        val sdk = mockk<OrchardMigrationSdk>()
        val router = FakeNavigationRouter().apply {
            activeEntry.value = ActiveNavigationEntry("send", "MigrationSending", foregroundActivation = 1)
        }
        val sendEmail = mockk<SendEmailUseCase>(relaxed = true)
        var lookups = 0
        val authorization = MigrationSendAuthorization()
        val args = authorization.issue(MigrationSendingArgs("fixture-owner")) { true }
        val vm = vm(
            sdk, router, args = args, sourceEntryId = "send", sendAuthorization = authorization,
            errorStateMapper = ErrorMapperUseCase(sendEmail, mockk(), mockk(relaxed = true)),
            lookupSdk = {
                lookups++
                throw IOException("Synthetic preparation failure")
            },
        )
        val collectJob = launch { vm.state.collect {} }
        advanceUntilIdle()
        val old = assertIs<LceError.BottomSheet>(vm.state.value.error).state

        router.activeEntry.value = ActiveNavigationEntry("scanner", null, foregroundActivation = 2)
        assertNotNull(old.secondaryAction).onClick()
        old.onBack()
        old.primaryAction.onClick()
        advanceUntilIdle()
        router.activeEntry.value = ActiveNavigationEntry("send", "MigrationSending", foregroundActivation = 3)
        advanceUntilIdle()
        old.primaryAction.onClick()
        old.onBack()
        advanceUntilIdle()

        assertEquals(1, lookups)
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
        verify { sendEmail wasNot Called }
        val reopened = assertIs<LceError.BottomSheet>(vm.state.value.error).state
        reopened.onBack()
        advanceUntilIdle()
        assertNull(vm.state.value.error)
        collectJob.cancel()
    }

    @Test
    fun anAmbiguousReviewedSubmissionOffersProgressWhileTheGrantIsActive() = runTest {
        val (ownerArgs, accounts) = recoveryOwner()
        val args = ownerArgs.copy(retryAnchorBoundaryHeight = 90L)
        val sdk = recoverySdk(nextTransferId = args.retryTransferId)
        val states = assertNotNull(sdk.getMigrationTransferStates())
        val row = states.transfers.single().copy(anchorBoundaryHeight = args.retryAnchorBoundaryHeight)
        coEvery { sdk.getMigrationTransferStates() } returns MigrationTransferStates(listOf(row), states.tipHeight)
        val expected = MigrationBroadcastRecovery(
            transfer = MigrationRecoveryTransfer(args.retryTransferId, args.retryScheduledHeight, isCrossing = true),
            id = MigrationBroadcastRecovery.legacy.id,
            submissionUncertain = true,
        )
        val storage = migrationRecoveryStorage()
        storage.writeRecovery(args.accountKeyId, MigrationBroadcastRecovery.legacy)
        val journal = MigrationBroadcastJournal(storage)
        val drive = mockk<MigrationDriveOnce> {
            every { permitsForeground(args.accountKeyId) } returns true
            coEvery { rearmCompletionIfActive(any(), any(), any()) } returns Unit
            coEvery { withExclusiveAccess<Any?>(args.accountKeyId, any()) } coAnswers {
                secondArg<suspend () -> Any?>().invoke()
            }
            coEvery { readMigrationDecision(sdk, args.accountKeyId, any(), any()) } coAnswers { sdk.nextStep() }
            coEvery { mayBroadcastCrossing(sdk) } returns true
            coEvery { armBroadcastRecovery(args.accountKeyId, row, MigrationBroadcastRecovery.legacy) } coAnswers {
                journal.arm(args.accountKeyId, row, MigrationBroadcastRecovery.legacy)
            }
        }
        coEvery { sdk.executeNextPendingTransfer(any(), any()) } coAnswers {
            assertEquals(expected, storage.readRecovery(args.accountKeyId))
            throw IOException("Synthetic submission with no SDK outcome")
        }
        val router = FakeNavigationRouter().apply {
            activeEntry.value = ActiveNavigationEntry("send", "MigrationSending", foregroundActivation = 1)
        }
        val authorization = MigrationSendAuthorization()
        val reviewed = authorization.issue(args, MigrationBroadcastRecovery.legacy) { true }
        val mapper = mockk<ErrorMapperUseCase>(relaxed = true)
        val vm = vm(
            sdk, router, args = reviewed, accounts = accounts, sourceEntryId = "send",
            sendAuthorization = authorization, pendingMigrationTorFailureStorageProvider = storage,
            migrationDriveOnce = drive, errorStateMapper = mapper,
        )
        val collectJob = launch { vm.state.collect {} }
        advanceUntilIdle()

        val original = assertIs<LceError.BottomSheet>(vm.state.value.error).state
        assertEquals(
            DesignR.string.migrationSending_statusUnknownTitle,
            assertIs<StringResource.ByResource>(original.title).resource,
        )
        assertEquals(
            DesignR.string.migration_common_progressTitle,
            assertIs<StringResource.ByResource>(original.primaryAction.text).resource,
        )
        assertNull(original.secondaryAction)
        assertNull(vm.state.value.content?.failureSheet)
        verify { mapper wasNot Called }

        router.activeEntry.value = ActiveNavigationEntry("other", null, foregroundActivation = 2)
        original.onBack()
        router.activeEntry.value = ActiveNavigationEntry("send", "MigrationSending", foregroundActivation = 3)
        advanceUntilIdle()
        original.primaryAction.onClick()
        assertTrue(router.stagedResults.isEmpty())

        assertIs<LceError.BottomSheet>(vm.state.value.error).state.primaryAction.onClick()
        val navigation = router.stagedResults.single()
        assertEquals("send", navigation.sourceEntryId)
        assertEquals(
            NavigationCommand.ReplaceAll(listOf(MigrationProgressArgs(args.accountKeyId))),
            navigation.buildCommand(),
        )
        assertEquals(expected, storage.readRecovery(args.accountKeyId))
        coVerify(exactly = 1) { sdk.executeNextPendingTransfer(any(), any()) }
        collectJob.cancel()
    }

    @Test
    fun aNoSendOutcomeDoesNotMaskRevocationDuringTheNextPreparation() = runTest {
        var permitted = true
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { executeNextPendingTransfer(any(), any()) } returns TransferAttemptOutcome.NothingDue
        }
        val router = FakeNavigationRouter().apply {
            activeEntry.value = ActiveNavigationEntry("send", "MigrationSending")
        }
        val authorization = MigrationSendAuthorization()
        val args = authorization.issue(MigrationSendingArgs("fixture-owner")) { permitted }
        var preparations = 0
        val vm = vm(
            sdk, router, args = args, sourceEntryId = "send", sendAuthorization = authorization,
            submissionSdk = {
                if (++preparations == 2) {
                    permitted = false
                    throw IOException("Synthetic failure preparing the next attempt")
                }
                sdk
            },
        )
        val collectJob = launch { vm.state.collect {} }
        advanceUntilIdle()

        assertEquals(2, preparations)
        coVerify(exactly = 1) { sdk.executeNextPendingTransfer(any(), any()) }
        assertNull(vm.state.value.error)
        val failure = assertNotNull(vm.state.value.content?.failureSheet)
        assertNull(failure.onRetry)
        assertEquals(
            DesignR.string.migrationSending_authorizationLost,
            assertIs<StringResource.ByResource>(failure.message).resource,
        )
        collectJob.cancel()
    }

    @Test
    fun recoveryRetriesTheCurrentTransferOrPreparationUsingTor() = runTest {
        for (isTransfer in listOf(true, false)) {
            val (args, accounts) = recoveryOwner()
            val sdk = recoverySdk(nextTransferId = 1L, isTransfer = isTransfer)
            vm(sdk, FakeNavigationRouter(), useTor = true, args = args, accounts = accounts)
            advanceUntilIdle()
            coVerify(exactly = 1) {
                sdk.executeNextPendingTransfer(NetworkPrivacyOptions(useTor = true), useEstimatedTip = true)
            }
        }
    }

    @Test
    fun recoveryRetryUsesTheSdkDecisionWhenTheScanTipStillWaits() = runTest {
        val (args, accounts) = recoveryOwner()
        val sdk = recoverySdk(nextTransferId = 1L, scanReady = false)
        vm(sdk, FakeNavigationRouter(), useTor = true, args = args, accounts = accounts)
        advanceUntilIdle()

        coVerify(exactly = 1) {
            sdk.executeNextPendingTransfer(NetworkPrivacyOptions(useTor = true), useEstimatedTip = true)
        }
    }

    @Test
    fun recoveryRetryWaitsWhileTheCrossingQuietWindowIsUnavailable() = runTest {
        val (args, accounts) = recoveryOwner()
        val sdk = recoverySdk(nextTransferId = 1L)
        val pending = mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true)
        val vm = vm(
            sdk, FakeNavigationRouter(), args = args, accounts = accounts,
            quietWindowReady = false, pendingMigrationTorFailureStorageProvider = pending,
        )
        val observation = launch { vm.state.collect {} }
        advanceUntilIdle()

        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
        coVerify(exactly = 0) { pending.store(any<String>(), any()) }
        assertTrue(vm.state.value.content?.canGoBack == true)
        observation.cancel()
    }

    @Test
    fun ownerMustStillMatchAfterTheCrossingCheckSuspends() = runTest {
        val (args, accounts) = recoveryOwner()
        val sdk = recoverySdk(nextTransferId = 1L)
        val entered = CompletableDeferred<Unit>()
        val ready = CompletableDeferred<Boolean>()
        val drive = mockk<MigrationDriveOnce> {
            every { permitsForeground(any()) } returns true
            coEvery { rearmCompletionIfActive(any(), any(), any()) } returns Unit
            coEvery { readMigrationDecision(sdk, args.accountKeyId, any(), any()) } coAnswers { sdk.nextStep() }
            coEvery { withExclusiveAccess<Any?>(any(), any()) } coAnswers {
                secondArg<suspend () -> Any?>().invoke()
            }
            coEvery { mayBroadcastCrossing(sdk) } coAnswers {
                entered.complete(Unit)
                ready.await()
            }
        }

        vm(sdk, FakeNavigationRouter(), args = args, accounts = accounts, migrationDriveOnce = drive)
        entered.await()
        every { accounts.allAccounts } returns MutableStateFlow(emptyList())
        ready.complete(true)
        advanceUntilIdle()

        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
    }

    @Test
    fun syncStartingDuringTheNativeTargetReadBlocksSubmission() = runTest {
        val (args, accounts) = recoveryOwner()
        val sdk = recoverySdk(nextTransferId = 1L)
        val transfers = sdk.getMigrationTransferStates()
        val readStarted = CompletableDeferred<Unit>()
        val finishRead = CompletableDeferred<Unit>()
        var syncing = false
        coEvery { sdk.getMigrationTransferStates() } coAnswers {
            readStarted.complete(Unit)
            finishRead.await()
            transfers
        }
        val drive = mockk<MigrationDriveOnce> {
            every { permitsForeground(any()) } returns true
            coEvery { rearmCompletionIfActive(any(), any(), any()) } returns Unit
            coEvery { readMigrationDecision(sdk, args.accountKeyId, any(), any()) } coAnswers { sdk.nextStep() }
            coEvery { withExclusiveAccess<Any?>(any(), any()) } coAnswers {
                secondArg<suspend () -> Any?>().invoke()
            }
            coEvery { mayBroadcastCrossing(sdk) } answers { !syncing }
        }

        vm(sdk, FakeNavigationRouter(), args = args, accounts = accounts, migrationDriveOnce = drive)
        readStarted.await()
        syncing = true
        finishRead.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
    }

    @Test
    fun syncStartingDuringTheRetryJournalWritePreservesThePreviousHold() = runTest {
        val (args, accounts) = recoveryOwner()
        val sdk = recoverySdk(nextTransferId = 1L)
        val previous = MigrationBroadcastRecovery.legacy
        val armed = previous.copy(submissionUncertain = true)
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var quiet = true
        val drive = mockk<MigrationDriveOnce> {
            every { permitsForeground(any()) } returns true
            coEvery { rearmCompletionIfActive(any(), any(), any()) } returns Unit
            coEvery { readMigrationDecision(sdk, args.accountKeyId, any(), any()) } coAnswers { sdk.nextStep() }
            coEvery { withExclusiveAccess<Any?>(any(), any()) } coAnswers {
                secondArg<suspend () -> Any?>().invoke()
            }
            coEvery { mayBroadcastCrossing(sdk) } answers { quiet }
            coEvery { armBroadcastRecovery(args.accountKeyId, any(), previous) } coAnswers {
                started.complete(Unit)
                finish.await()
                armed
            }
            coEvery { restoreRecoveryIfUnsubmitted(args.accountKeyId, armed, previous) } returns Unit
        }
        vm(sdk, FakeNavigationRouter(), args = args, accounts = accounts, migrationDriveOnce = drive)
        started.await()
        quiet = false
        finish.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
        coVerify(exactly = 1) { drive.restoreRecoveryIfUnsubmitted(args.accountKeyId, armed, previous) }
    }

    @Test
    fun callerCancellationDuringJournalArmingRestoresTheHoldBeforeNativeEntry() = runTest {
        val (args, accounts) = recoveryOwner()
        val sdk = recoverySdk(nextTransferId = 1L)
        val previous = MigrationBroadcastRecovery.legacy
        val armed = previous.copy(submissionUncertain = true)
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val drive = mockk<MigrationDriveOnce> {
            every { permitsForeground(any()) } returns true
            coEvery { rearmCompletionIfActive(any(), any(), any()) } returns Unit
            coEvery { readMigrationDecision(sdk, args.accountKeyId, any(), any()) } coAnswers { sdk.nextStep() }
            coEvery { withExclusiveAccess<Any?>(any(), any()) } coAnswers {
                secondArg<suspend () -> Any?>().invoke()
            }
            coEvery { mayBroadcastCrossing(sdk) } returns true
            coEvery { armBroadcastRecovery(args.accountKeyId, any(), previous) } coAnswers {
                started.complete(Unit)
                finish.await()
                armed
            }
            coEvery { restoreRecoveryIfUnsubmitted(args.accountKeyId, armed, previous) } returns Unit
        }
        val authorization = MigrationSendAuthorization()
        val reviewed = authorization.issue(args, previous) { true }
        val router = FakeNavigationRouter().apply {
            activeEntry.value = ActiveNavigationEntry("send", "MigrationSending")
        }
        val vm = vm(
            sdk, router, args = reviewed, accounts = accounts, migrationDriveOnce = drive,
            sourceEntryId = "send", sendAuthorization = authorization,
        )
        started.await()
        vm.viewModelScope.cancel()
        finish.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
        coVerify(exactly = 1) { drive.restoreRecoveryIfUnsubmitted(args.accountKeyId, armed, previous) }
    }

    @Test
    fun sdkNotReadyLeavesTheOriginalExplicitRecoveryRecord() = runTest {
        val (args, accounts) = recoveryOwner()
        val sdk = recoverySdk(nextTransferId = 1L)
        val previous = MigrationBroadcastRecovery.legacy
        val armed = previous.copy(submissionUncertain = true)
        val drive = mockk<MigrationDriveOnce> {
            every { permitsForeground(any()) } returns true
            coEvery { rearmCompletionIfActive(any(), any(), any()) } returns Unit
            coEvery { readMigrationDecision(sdk, args.accountKeyId, any(), any()) } coAnswers { sdk.nextStep() }
            coEvery { withExclusiveAccess<Any?>(any(), any()) } coAnswers {
                secondArg<suspend () -> Any?>().invoke()
            }
            coEvery { mayBroadcastCrossing(sdk) } returns true
            coEvery { armBroadcastRecovery(args.accountKeyId, any(), previous) } returns armed
            coEvery { restoreRecoveryIfUnsubmitted(args.accountKeyId, armed, previous) } returns Unit
            coEvery { verifyAcknowledgedBroadcast(sdk, TransferAttemptOutcome.NothingDue, armed) } returns false
            coEvery { recordCrossingOutcome(args.accountKeyId, any(), armed, false) } returns Unit
        }
        coEvery { sdk.executeNextPendingTransfer(any(), any()) } returns TransferAttemptOutcome.NothingDue
        vm(sdk, FakeNavigationRouter(), args = args, accounts = accounts, migrationDriveOnce = drive)
        advanceUntilIdle()

        coVerify(atLeast = 1) { sdk.executeNextPendingTransfer(any(), any()) }
        coVerify(atLeast = 1) { drive.restoreRecoveryIfUnsubmitted(args.accountKeyId, armed, previous) }
    }

    @Test
    fun aGenericSuccessReturnsToProgressWhenTheReviewedRowIsUnconfirmed() = runTest {
        val (args, accounts) = recoveryOwner()
        val sdk = recoverySdk(nextTransferId = 1L)
        coEvery { sdk.executeNextPendingTransfer(any(), any()) } returns
            TransferAttemptOutcome.Executed(TransferResult.Success(TransactionId.new(ByteArray(32))))
        val router = FakeNavigationRouter()
        val schedule = mockk<ScheduleNextMigrationWindowUseCase>(relaxed = true)
        vm(sdk, router, args = args, accounts = accounts, scheduleNextMigrationWindow = schedule)
        advanceUntilIdle()

        assertEquals(1, router.backCount)
        assertTrue(router.replacedRoutes.isEmpty())
        coVerify(exactly = 0) { schedule(any(), any()) }
        coVerify(exactly = 1) { schedule.reconcileAfterSubmission(args.accountKeyId) }
    }

    @Test
    fun recoveryRetryLeavesReplacementTransferAndMarkerUntouched() = runTest {
        val (args, accounts) = recoveryOwner()
        val sdk = recoverySdk(nextTransferId = 2L)
        val pending = recoveryStorage()
        val vm = vm(
            sdk, FakeNavigationRouter(), args = args, accounts = accounts,
            pendingMigrationTorFailureStorageProvider = pending,
        )
        val collectJob = launch { vm.state.collect {} }
        advanceUntilIdle()

        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
        coVerify(exactly = 0) { pending.store(any<String>(), any()) }
        assertTrue(vm.state.value.content?.canGoBack == true)
        collectJob.cancel()

        val authorization = MigrationSendAuthorization()
        val approved = authorization.issue(args, MigrationBroadcastRecovery.legacy) { true }
        val entry = ActiveNavigationEntry("sending", null)
        val router = FakeNavigationRouter().apply { activeEntry.value = entry }
        val sdkWithOriginalRow = recoverySdk(nextTransferId = 1L)
        coEvery { pending.readRecovery(args.accountKeyId) } returns MigrationBroadcastRecovery.legacy.copy(id = "new")
        vm(sdkWithOriginalRow, router, args = approved, accounts = accounts, sourceEntryId = entry.id,
            pendingMigrationTorFailureStorageProvider = pending, sendAuthorization = authorization)
        advanceUntilIdle()
        coVerify(exactly = 0) { sdkWithOriginalRow.nextStep() }
        coVerify(exactly = 0) { sdkWithOriginalRow.executeNextPendingTransfer(any(), any()) }
    }

    @Test
    fun recoveryRetryDoesNotSendAfterAccountSwitch() = runTest {
        val (args, accounts) = recoveryOwner(selected = false)
        val sdk = recoverySdk(nextTransferId = 1L)
        vm(sdk, FakeNavigationRouter(), args = args, accounts = accounts)
        advanceUntilIdle()
        coVerify(exactly = 0) { sdk.getMigrationTransferStates() }
        coVerify(exactly = 0) { sdk.nextStep() }
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
    }

}

@OptIn(ExperimentalCoroutinesApi::class)
abstract class MigrationSendingFixture {
    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    protected fun recoveryOwner(selected: Boolean = true): Pair<MigrationSendingArgs, AccountDataSource> {
        val account = AccountFixture.new(accountUuid = UUID.fromString("00000000-0000-0000-0000-000000000001"))
        val owner = mockk<WalletAccount> {
            every { sdkAccount } returns account
            every { isSelected } returns selected
        }
        val accounts = mockk<AccountDataSource> {
            every { allAccounts } returns MutableStateFlow(listOf(owner))
        }
        return MigrationSendingArgs(account.accountUuid.toStorageKeyId(), 1L, 100L) to accounts
    }

    protected fun recoverySdk(
        nextTransferId: Long,
        isTransfer: Boolean = true,
        scanReady: Boolean = true,
    ) = mockk<OrchardMigrationSdk> {
        coEvery { getMigrationTransferStates() } returns
            MigrationTransferStates(
                transfers = listOf(
                    MigrationTransferState(
                        id = 1L,
                        isTransfer = isTransfer,
                        isSent = false,
                        isProved = true,
                        scheduledHeight = 100L,
                        anchorBoundaryHeight = null,
                        ready = scanReady,
                        action = MigrationNextAction.BROADCAST.takeIf { scanReady },
                        blocker = MigrationBlocker.SCHEDULE.takeUnless { scanReady },
                    )
                ),
                tipHeight = if (scanReady) 101L else 95L,
            )
        coEvery { nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Broadcast(nextTransferId), null)
        coEvery { executeNextPendingTransfer(any(), any()) } returns
            TransferAttemptOutcome.Executed(TransferResult.NetworkError(retryable = false, isTorFailure = false))
    }

    protected fun recoveryStorage(): PendingMigrationTorFailureStorageProvider =
        mockk(relaxed = true) { coEvery { readRecovery(any()) } returns MigrationBroadcastRecovery.legacy }

    protected fun vm(
        sdk: OrchardMigrationSdk,
        router: FakeNavigationRouter,
        pendingMigrationTorFailureStorageProvider: PendingMigrationTorFailureStorageProvider = recoveryStorage(),
        useTor: Boolean = false,
        quietWindowReady: Boolean = true,
        migrationDriveOnce: MigrationDriveOnce =
            mockk {
                every { permitsForeground(any()) } returns true
                coEvery { rearmCompletionIfActive(any(), any(), any()) } returns Unit
                coEvery { readMigrationDecision(sdk, any(), any(), any()) } coAnswers { sdk.nextStep() }
                coEvery { mayBroadcastCrossing(sdk) } returns quietWindowReady
                coEvery { armBroadcastRecovery(any(), any(), any()) } returns MigrationBroadcastRecovery.legacy
                coEvery { restoreRecoveryIfUnsubmitted(any(), any(), any()) } returns Unit
                coEvery { verifyAcknowledgedBroadcast(any(), any(), any()) } answers {
                    val result = secondArg<TransferAttemptOutcome>() as? TransferAttemptOutcome.Executed
                    thirdArg<MigrationBroadcastRecovery?>() == null && result?.result is TransferResult.Success
                }
                coEvery { recordCrossingOutcome(any(), any(), any(), any()) } returns Unit
                coEvery { recordTorFailure(any(), any()) } returns Unit
                coEvery { withExclusiveAccess<Any?>(any(), any()) } coAnswers {
                    secondArg<suspend () -> Any?>().invoke()
                }
            },
        args: MigrationSendingArgs = MigrationSendingArgs("fixture-owner"),
        accounts: AccountDataSource? = null,
        scheduleNextMigrationWindow: ScheduleNextMigrationWindowUseCase = mockk(relaxed = true),
        sourceEntryId: String? = null,
        sendAuthorization: MigrationSendAuthorization = MigrationSendAuthorization(),
        errorStateMapper: ErrorMapperUseCase = mockk(relaxed = true),
        readTor: suspend () -> Boolean = { useTor },
        lookupSdk: suspend () -> OrchardMigrationSdk? = { sdk },
        submissionSdk: suspend () -> OrchardMigrationSdk? = { sdk },
    ) = MigrationSendingVM(
        args = args,
        getOrchardMigrationSdk =
            mockk<GetOrchardMigrationSdkUseCase> {
                coEvery { fromHydratedAccounts(args.accountKeyId) } coAnswers { lookupSdk() }
            },
        scheduleNextMigrationWindow = scheduleNextMigrationWindow,
        navigationRouter = router,
        errorStateMapper = errorStateMapper,
        isMigrationTorEnabledStorageProvider =
            mockk<IsMigrationTorEnabledStorageProvider> {
                coEvery { this@mockk.get(args.accountKeyId) } coAnswers { readTor() }
            },
        pendingMigrationTorFailureStorageProvider = pendingMigrationTorFailureStorageProvider,
        migrationDriveOnce = migrationDriveOnce,
        submissionTransport = fixtureSubmissionTransport { submissionSdk() },
        sourceEntryId = sourceEntryId,
        accounts = accounts,
        sendAuthorization = sendAuthorization,
    )

    protected class FakeNavigationRouter : NavigationRouter {
        override val activeEntry = MutableStateFlow<ActiveNavigationEntry?>(null)
        val forwardedRoutes = mutableListOf<Any>()
        val replacedRoutes = mutableListOf<Any>()
        val stagedResults = mutableListOf<NavigationCommand.ForEntry>()
        var backCount = 0

        override fun forward(vararg routes: Any) {
            forwardedRoutes.addAll(routes.toList())
        }

        override fun replace(vararg routes: Any) {
            replacedRoutes.addAll(routes.toList())
        }

        override fun replaceAll(vararg routes: Any) = Unit

        override fun replaceFrom(route: KClass<*>, vararg routes: Any) = Unit

        override fun back() {
            backCount++
        }

        override fun backTo(route: KClass<*>) = Unit

        override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) {
            (block(null) as? NavigationCommand.ForEntry)?.let(stagedResults::add)
        }

        override fun backToRoot() = Unit

        override fun observePipeline(): Flow<BaseNavigationCommand> = emptyFlow()
    }
}
