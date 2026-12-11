package co.electriccoin.zcash.ui.common.usecase

import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

@OptIn(ExperimentalCoroutinesApi::class)
class ContactMutationOwnershipTest {
    @Test
    fun saveCannotUseANewGrantAfterValidation() = runTest {
        assertSaveAbandoned {
            appAccess.lock()
            appAccess.unlock()
        }
    }

    @Test
    fun validationFailureFromAnOldVisitIsDiscarded() = runTest {
        assertSaveAbandoned(validationFailure = IllegalStateException("Synthetic SDK failure")) {
            activeEntry.value = ActiveNavigationEntry("other", null)
        }
    }

    @Test
    fun saveCannotUseANewWalletAfterValidation() = runTest {
        assertSaveAbandoned { walletWriteAccess.replaceWallet {} }
    }

    @Test
    fun saveCannotUseANewVisitToTheSameEntryAfterValidation() = runTest {
        assertSaveAbandoned { activeEntry.value = origin.copy(foregroundActivation = 1L) }
    }

    @Test
    fun deleteCompletesWithoutClosingAnOverlayThatOpenedDuringTheWrite() = runTest {
        val fixture = Fixture()
        val entryClosed = CompletableDeferred<Unit>()
        val contact = mockk<EnhancedABContact>()
        coEvery { fixture.repository.deleteContact(contact, any()) } coAnswers { entryClosed.await() }

        val deletion = async { fixture.delete(contact, fixture.origin.id) }
        runCurrent()
        coVerify(exactly = 1) { fixture.repository.deleteContact(contact, any()) }
        fixture.activeEntry.value = ActiveNavigationEntry("other", null)
        entryClosed.complete(Unit)

        assertEquals(ABContactSaveResult.Saved, deletion.await())
        verify(exactly = 0) { fixture.navigation.back() }
        verify(exactly = 0) { fixture.navigation.custom(any()) }
    }

    @Test
    fun rejectedStorageAdmissionAfterWalletReplacementEndsTheOldAction() = runTest {
        val fixture = Fixture()
        val rejected = CompletableDeferred<Unit>()
        coEvery { fixture.repository.saveContact(any(), any(), any(), any()) } coAnswers {
            rejected.await()
            error("Synthetic wallet write rejection")
        }
        val mutation = async {
            fixture.save("Alias", "1BoatSLRHtKNngkdXEeobR76b53LETtpyT", "btc", fixture.origin.id)
        }
        runCurrent()
        coVerify(exactly = 1) { fixture.repository.saveContact(any(), any(), any(), any()) }

        fixture.walletWriteAccess.replaceWallet {}
        rejected.complete(Unit)

        assertEquals(ABContactSaveResult.ActionEnded, mutation.await())
        verify(exactly = 0) { fixture.navigation.back() }
    }

    @Test
    fun successClosesOnlyTheOriginalVisitAndRechecksTheGrantAtDelivery() = runTest {
        val fixture = Fixture()
        val command = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        every { fixture.navigation.custom(capture(command)) } returns Unit

        val result = fixture.save("Alias", "1BoatSLRHtKNngkdXEeobR76b53LETtpyT", "btc", fixture.origin.id)

        assertEquals(ABContactSaveResult.Saved, result)
        val close = assertIs<NavigationCommand.ForEntry>(command.captured(null))
        assertEquals(fixture.origin.id, close.sourceEntryId)
        assertEquals(NavigationCommand.Back, close.buildCommand())
        fixture.appAccess.lock()
        fixture.appAccess.unlock()
        assertFalse(close.isStillAllowed())
        verify(exactly = 0) { fixture.navigation.back() }
    }

    private suspend fun TestScope.assertSaveAbandoned(
        validationFailure: Exception? = null,
        withdraw: suspend Fixture.() -> Unit,
    ) {
        val fixture = Fixture()
        val validation = CompletableDeferred<AddressType>()
        coEvery { fixture.synchronizer.validateAddress("synthetic") } coAnswers { validation.await() }
        val save = async { fixture.save("Alias", "synthetic", null, fixture.origin.id) }
        runCurrent()
        coVerify(exactly = 1) { fixture.synchronizer.validateAddress("synthetic") }

        fixture.withdraw()
        if (validationFailure == null) {
            validation.complete(AddressType.Unified)
        } else {
            validation.completeExceptionally(validationFailure)
        }

        assertEquals(ABContactSaveResult.ActionEnded, save.await())
        coVerify(exactly = 0) { fixture.repository.saveContact(any(), any(), any(), any()) }
        verify(exactly = 0) { fixture.navigation.back() }
    }

    private class Fixture {
        val origin = ActiveNavigationEntry("contact", null)
        val activeEntry = MutableStateFlow<ActiveNavigationEntry?>(origin)
        val navigation = mockk<NavigationRouter>(relaxed = true) {
            every { activeEntry } returns this@Fixture.activeEntry
            every { pendingNavigation } returns null
        }
        val appAccess = AppAccessSession().apply { unlock() }
        val walletWriteAccess = WalletWriteAccess()
        val repository = mockk<AddressBookRepository>(relaxed = true)
        val synchronizer = mockk<Synchronizer>()
        private val provider = mockk<SynchronizerProvider> {
            every { synchronizer } returns MutableStateFlow(this@Fixture.synchronizer)
            every { isCurrentEngine(this@Fixture.synchronizer) } returns true
        }
        private val access = ContactMutationAccess(navigation, appAccess, walletWriteAccess)

        val save = SaveABContactUseCase(repository, access, provider)
        val delete = DeleteABContactUseCase(repository, access)
    }
}
