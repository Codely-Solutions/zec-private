package co.electriccoin.zcash.ui.screen.redeemgift.paste

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.GiftCardLinkStoreImpl
import co.electriccoin.zcash.ui.common.usecase.ClearClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.ClipboardTextIdentity
import co.electriccoin.zcash.ui.common.usecase.ClipboardTextSample
import co.electriccoin.zcash.ui.common.usecase.ReadClipboardTextUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.redeemgift.RecordingNavigationRouter
import co.electriccoin.zcash.ui.screen.redeemgift.RedeemGiftArgs
import co.electriccoin.zcash.ui.screen.redeemgift.navigateToRedeemGiftCard
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The paste link screen only lets gift card links through, hands them to the redeem screen by id only, and clears a
 * pasted link from the clipboard once it has been taken.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PasteGiftCardLinkVMTest {
    private lateinit var dispatcher: TestDispatcher

    @BeforeTest
    fun setUp() {
        dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun anEmptyFieldOffersPasteAndCannotContinue() =
        runTest(dispatcher) {
            val env = Env(this)

            val state = env.state
            assertEquals(stringRes(""), state.field.value)
            assertNull(state.field.error)
            assertNull(state.invalidHint)
            assertEquals(stringRes(R.string.redeemGift_paste_paste), state.fieldButton.text)
            assertEquals(R.drawable.ic_copy, state.fieldButton.icon)
            assertFalse(state.continueButton.isEnabled)

            state.continueButton.onClick()
            runCurrent()
            assertTrue(env.router.replacedFrom.isEmpty())
        }

    @Test
    fun pastingAGiftLinkEnablesContinueAndOffersClear() =
        runTest(dispatcher) {
            val env = Env(this, clipboard = "  $LINK\n")

            env.state.fieldButton.onClick()
            runCurrent()

            val state = env.state
            assertEquals(stringRes(LINK), state.field.value)
            assertNull(state.field.error)
            assertNull(state.invalidHint)
            assertEquals(stringRes(R.string.redeemGift_paste_clear), state.fieldButton.text)
            assertNull(state.fieldButton.icon)
            assertTrue(state.continueButton.isEnabled)
        }

    @Test
    fun somethingElseIsInvalidAndCannotContinue() =
        runTest(dispatcher) {
            val env = Env(this, clipboard = "zodl.com/gift/8f2k")

            env.state.fieldButton.onClick()
            runCurrent()

            val state = env.state
            assertNotNull(state.field.error)
            assertEquals(stringRes(R.string.redeemGift_paste_invalid), state.invalidHint)
            assertEquals(stringRes(R.string.redeemGift_paste_clear), state.fieldButton.text)
            assertFalse(state.continueButton.isEnabled)

            state.continueButton.onClick()
            runCurrent()
            assertTrue(env.router.replacedFrom.isEmpty())
            verify(exactly = 0) { env.clearClipboard(any()) }
        }

    @Test
    fun aLinkBeingTypedIsNotInvalidYet() =
        runTest(dispatcher) {
            val env = Env(this)

            listOf("h", "HTTPS://", " https://gift.zo", "https://gift.zodl.com/", "https://link.vizor.cash/pay")
                .forEach { partial ->
                    env.state.field.onValueChange(partial)
                    runCurrent()

                    val state = env.state
                    assertNull(state.field.error, partial)
                    assertNull(state.invalidHint, partial)
                    assertFalse(state.continueButton.isEnabled, partial)
                }
        }

    @Test
    fun typingPastAnyGiftLinkPrefixIsInvalid() =
        runTest(dispatcher) {
            val env = Env(this)

            listOf("https://gift.zodl.org", "x", "https://link.vizor.cash/payment-links/close#").forEach { text ->
                env.state.field.onValueChange(text)
                runCurrent()

                assertNotNull(env.state.field.error, text)
                assertEquals(stringRes(R.string.redeemGift_paste_invalid), env.state.invalidHint, text)
            }
        }

    @Test
    fun clearEmptiesTheField() =
        runTest(dispatcher) {
            val env = Env(this, clipboard = "not a link")
            env.state.fieldButton.onClick()
            runCurrent()

            env.state.fieldButton.onClick()
            runCurrent()

            val state = env.state
            assertEquals(stringRes(""), state.field.value)
            assertNull(state.invalidHint)
            assertEquals(stringRes(R.string.redeemGift_paste_paste), state.fieldButton.text)
            assertFalse(state.continueButton.isEnabled)
        }

    @Test
    fun anEmptyClipboardLeavesTheFieldEmpty() =
        runTest(dispatcher) {
            val env = Env(this, clipboard = null)

            env.state.fieldButton.onClick()
            runCurrent()

            assertEquals(stringRes(""), env.state.field.value)
            assertFalse(env.state.continueButton.isEnabled)
        }

    @Test
    fun continueOpensTheRedeemScreenWithThePastedLinkAndClearsTheClipboard() =
        runTest(dispatcher) {
            val env = Env(this, clipboard = " $LINK ")
            env.state.fieldButton.onClick()
            runCurrent()

            env.state.continueButton.onClick()
            runCurrent()

            val args = env.router.redeemReplacingGiftCardScan().single()
            assertEquals(LINK, env.store.take(args.linkId))
            verify(exactly = 1) { env.clearClipboard(any()) }
        }

    @Test
    fun aPastedLinkEditedBeforeContinueStillClearsTheClipboard() =
        runTest(dispatcher) {
            val env = Env(this, clipboard = LINK)
            env.state.fieldButton.onClick()
            runCurrent()

            env.state.field.onValueChange(OTHER_LINK)
            runCurrent()
            env.state.continueButton.onClick()
            runCurrent()

            val args = env.router.redeemReplacingGiftCardScan().single()
            assertEquals(OTHER_LINK, env.store.take(args.linkId))
            verify(exactly = 1) { env.clearClipboard(any()) }
        }

    @Test
    fun theStateNeverPrintsTheLink() =
        runTest(dispatcher) {
            val env = Env(this)

            env.state.field.onValueChange(LINK)
            runCurrent()

            assertFalse(env.state.toString().contains(LINK_SECRET))
            assertFalse(env.state.toString().contains("gift.zodl.com"))
        }

    @Test
    fun aTypedLinkIsTrimmedAndLeavesTheClipboardAlone() =
        runTest(dispatcher) {
            val env = Env(this, clipboard = "something else")

            env.state.field.onValueChange("  $LINK ")
            runCurrent()
            assertTrue(env.state.continueButton.isEnabled)
            env.state.continueButton.onClick()
            runCurrent()

            val args = env.router.redeemReplacingGiftCardScan().single()
            assertEquals(LINK, env.store.take(args.linkId))
            verify(exactly = 0) { env.clearClipboard(any()) }
        }

    @Test
    fun aDoubleTapOnContinueOpensTheRedeemScreenOnce() =
        runTest(dispatcher) {
            val env = Env(this)
            env.state.field.onValueChange(LINK)
            runCurrent()

            val continueButton = env.state.continueButton
            continueButton.onClick()
            continueButton.onClick()
            runCurrent()

            assertEquals(1, env.router.redeemReplacingGiftCardScan().size)
        }

    @Test
    fun backReturnsToTheScanner() =
        runTest(dispatcher) {
            val env = Env(this)

            env.state.onBack()
            runCurrent()

            assertEquals(1, env.router.backCount)
            assertTrue(env.router.replacedFrom.isEmpty())
            verify(exactly = 0) { env.clearClipboard(any()) }
        }

    @Test
    fun backAfterPastingClearsTheClipboard() =
        runTest(dispatcher) {
            val env = Env(this, clipboard = LINK)
            env.state.fieldButton.onClick()
            runCurrent()

            env.state.onBack()
            runCurrent()

            assertEquals(1, env.router.backCount)
            assertTrue(env.router.redeemReplacingGiftCardScan().isEmpty())
            verify(exactly = 1) { env.clearClipboard(any()) }
        }

    @Test
    fun backAfterPastingUnrelatedTextLeavesTheClipboardAlone() =
        runTest(dispatcher) {
            val env = Env(this, clipboard = "not a link")
            env.state.fieldButton.onClick()
            runCurrent()
            env.state.fieldButton.onClick()
            runCurrent()

            env.state.onBack()
            runCurrent()

            verify(exactly = 0) { env.clearClipboard(any()) }
        }

    @Test
    fun backAfterTypingLeavesTheClipboardAlone() =
        runTest(dispatcher) {
            val env = Env(this, clipboard = "something else")
            env.state.field.onValueChange(LINK)
            runCurrent()

            env.state.onBack()
            runCurrent()

            assertEquals(1, env.router.backCount)
            verify(exactly = 0) { env.clearClipboard(any()) }
        }

    @Test
    fun continueClearsTheFieldSoTheLinkDoesNotLinger() =
        runTest(dispatcher) {
            val env = Env(this, clipboard = LINK)
            env.state.fieldButton.onClick()
            runCurrent()

            env.state.continueButton.onClick()
            runCurrent()

            assertEquals(stringRes(""), env.state.field.value)
            assertFalse(env.state.continueButton.isEnabled)
            assertEquals(1, env.router.redeemReplacingGiftCardScan().size)
        }

    @Test
    fun backAfterContinueDoesNotClearTheClipboardAgain() =
        runTest(dispatcher) {
            val env = Env(this, clipboard = LINK)
            env.state.fieldButton.onClick()
            runCurrent()
            env.state.continueButton.onClick()
            runCurrent()

            env.state.onBack()
            runCurrent()

            verify(exactly = 1) { env.clearClipboard(any()) }
        }

    @Test
    fun backPreservesAReplacementClipboardItem() =
        runTest(dispatcher) {
            val env = Env(this, clipboard = LINK)
            env.state.fieldButton.onClick()
            runCurrent()

            env.clipboard = "unrelated copied text"
            env.state.onBack()
            runCurrent()

            assertEquals("unrelated copied text", env.clipboard)
            verify(exactly = 1) { env.clearClipboard(any()) }
        }

    @Test
    fun continuePreservesALaterCopyWithTheSameText() =
        runTest(dispatcher) {
            val env = Env(this, clipboard = LINK)
            env.state.fieldButton.onClick()
            runCurrent()

            env.clipboard = LINK
            env.state.continueButton.onClick()
            runCurrent()

            assertEquals(LINK, env.clipboard)
            verify(exactly = 1) { env.clearClipboard(any()) }
        }

    @Test
    fun aRecognizedPrefixWithoutAValidGiftPayloadRemainsInClipboardOnBack() = runTest(dispatcher) {
        val invalid = "https://gift.zodl.com/#fixture-with-no-gift"
        val env = Env(this, clipboard = invalid)
        env.state.fieldButton.onClick()
        runCurrent()
        env.state.onBack()
        runCurrent()
        assertEquals(invalid, env.clipboard)
        verify(exactly = 0) { env.clearClipboard(any()) }
    }

    @Test
    fun continuingWithAnEditedGiftDoesNotClearTheMalformedOriginal() = runTest(dispatcher) {
        val env = Env(this, clipboard = "$LINK&extra")
        env.state.fieldButton.onClick()
        runCurrent()
        env.state.field.onValueChange(LINK)
        runCurrent()
        env.state.continueButton.onClick()
        runCurrent()

        val args = env.router.redeemReplacingGiftCardScan().single()
        assertEquals(LINK, env.store.take(args.linkId))
        assertEquals("$LINK&extra", env.clipboard)
        verify(exactly = 0) { env.clearClipboard(any()) }
    }

    @Test
    fun aLaterPasteCancelsThePendingHandoffAndKeepsTheNewClipboardOwner() = runTest(dispatcher) {
        val parserEntered = CompletableDeferred<Unit>()
        val finishParser = CompletableDeferred<Boolean>()
        val env = Env(this, clipboard = LINK, verifyGiftPayload = {
            parserEntered.complete(Unit)
            finishParser.await()
        })
        env.state.fieldButton.onClick()
        runCurrent()
        env.state.continueButton.onClick()
        parserEntered.await()

        env.state.fieldButton.onClick()
        runCurrent()
        val newer = "https://gift.zodl.com/#different-synthetic-link"
        env.clipboard = newer
        env.state.fieldButton.onClick()
        runCurrent()

        finishParser.complete(true)
        runCurrent()
        assertEquals(stringRes(newer), env.state.field.value)
        assertEquals(newer, env.clipboard)
        assertTrue(env.router.replacedFrom.isEmpty())
        verify(exactly = 0) { env.clearClipboard(any()) }
    }

    @Test
    fun aQueuedSameEntryHandoffCannotUseTheNewPaste() = runTest(dispatcher) {
        val env = Env(this, clipboard = LINK, scoped = true, verifyGiftPayload = { true })
        env.state.fieldButton.onClick()
        runCurrent()
        env.state.continueButton.onClick()
        runCurrent()
        val stale = assertNotNull(env.queued)
        assertTrue(stale.isStillAllowed())

        env.state.fieldButton.onClick()
        runCurrent()
        env.clipboard = OTHER_LINK
        env.state.fieldButton.onClick()
        runCurrent()

        assertFalse(stale.isStillAllowed())
        stale.acknowledge(false)
        runCurrent()
        assertEquals(OTHER_LINK, env.clipboard)
        verify(exactly = 0) { env.clearClipboard(any()) }

        env.state.continueButton.onClick()
        runCurrent()
        val current = assertNotNull(env.queued)
        assertTrue(current.isStillAllowed())
        val command = current.buildCommand() as NavigationCommand.ReplaceFrom
        val args = command.routes.single() as RedeemGiftArgs
        current.acknowledge(true)
        runCurrent()
        assertEquals(OTHER_LINK, env.store.take(args.linkId))
        assertNull(env.clipboard)
    }

    @Test
    fun backSupersedesContinueWhileTheOriginalPayloadIsBeingChecked() = runTest(dispatcher) {
        val finishBack = CompletableDeferred<Boolean>()
        var parses = 0
        val env = Env(this, clipboard = LINK, verifyGiftPayload = {
            if (++parses == 1) awaitCancellation()
            finishBack.await()
        })
        env.state.fieldButton.onClick()
        runCurrent()
        env.state.continueButton.onClick()
        runCurrent()
        assertEquals(1, parses)

        env.state.onBack()
        runCurrent()
        env.state.continueButton.onClick()
        env.state.field.onValueChange(OTHER_LINK)
        env.state.fieldButton.onClick()
        runCurrent()
        assertEquals(2, parses)
        assertEquals(stringRes(LINK), env.state.field.value)
        finishBack.complete(true)
        runCurrent()

        assertEquals(1, env.router.backCount)
        assertTrue(env.router.redeemReplacingGiftCardScan().isEmpty())
        assertNull(env.clipboard)
        verify(exactly = 1) { env.clearClipboard(any()) }
    }

    @Test
    fun aDelayedContinueCannotConsumeTheClipboardAfterRelockAndUnlock() = runTest(dispatcher) {
        val parse = CompletableDeferred<Boolean>()
        val env = Env(this, clipboard = LINK, scoped = true, verifyGiftPayload = { parse.await() })
        env.state.fieldButton.onClick()
        runCurrent()
        env.state.continueButton.onClick()
        runCurrent()
        env.appAccess.lock()
        env.appAccess.unlock()
        parse.complete(true)
        runCurrent()

        assertNull(env.queued)
        assertEquals(LINK, env.clipboard)
        verify(exactly = 0) { env.clearClipboard(any()) }

        env.state.continueButton.onClick()
        runCurrent()
        val current = assertNotNull(env.queued)
        assertTrue(current.isStillAllowed())
        val command = assertIs<NavigationCommand.ReplaceFrom>(current.buildCommand())
        current.acknowledge(true)
        runCurrent()
        assertEquals(LINK, env.store.take(assertIs<RedeemGiftArgs>(command.routes.single()).linkId))
        assertNull(env.clipboard)
    }

    @Test
    fun aDelayedBackCannotConsumeTheClipboardAfterTheSameEntryReturns() = runTest(dispatcher) {
        val parse = CompletableDeferred<Boolean>()
        val env = Env(this, clipboard = LINK, scoped = true, verifyGiftPayload = { parse.await() })
        env.state.fieldButton.onClick()
        runCurrent()
        env.state.onBack()
        runCurrent()
        env.activeEntry.value = ActiveNavigationEntry("other", null, foregroundActivation = 1)
        runCurrent()
        env.activeEntry.value = ActiveNavigationEntry("gift-paste", null, foregroundActivation = 2)
        parse.complete(true)
        runCurrent()

        assertNull(env.queued)
        assertEquals(LINK, env.clipboard)
        verify(exactly = 0) { env.clearClipboard(any()) }

        env.state.onBack()
        runCurrent()
        val current = assertNotNull(env.queued)
        assertTrue(current.isStillAllowed())
        assertEquals(NavigationCommand.Back, current.buildCommand())
        current.acknowledge(true)
        runCurrent()
        assertNull(env.clipboard)
    }

    private class Env(
        scope: TestScope,
        clipboard: String? = null,
        verifyGiftPayload: suspend (String) -> Boolean = { it == LINK },
        scoped: Boolean = false,
    ) {
        private var clipboardWrite = 1L
        var clipboard = clipboard
            set(value) {
                field = value
                clipboardWrite++
            }

        private val sample: ClipboardTextSample?
            get() = clipboard?.let { ClipboardTextSample(it, ClipboardTextIdentity(clipboardWrite, "fixture", it)) }

        val store = GiftCardLinkStoreImpl()
        val router = RecordingNavigationRouter()
        var queued: NavigationCommand.ForEntry? = null
        val appAccess = AppAccessSession().apply { unlock() }
        val activeEntry = MutableStateFlow(ActiveNavigationEntry("gift-paste", null))
        private val navigation: NavigationRouter = if (scoped) {
            mockk(relaxed = true) {
                val entry = mockk<NavBackStackEntry> { every { id } returns "gift-paste" }
                every { activeEntry } returns this@Env.activeEntry
                every { custom(any()) } answers {
                    val buildCommand = firstArg<(NavBackStackEntry?) -> NavigationCommand?>()
                    queued = buildCommand(entry) as? NavigationCommand.ForEntry
                }
            }
        } else {
            router
        }
        val clearClipboard = mockk<ClearClipboardUseCase> {
            every { this@mockk.invoke(any()) } answers {
                val current = sample?.ownership
                if (current != null && firstArg<ClipboardTextIdentity>().matches(current)) this@Env.clipboard = null
            }
        }
        private val navigate = spyk(navigateToRedeemGiftCard(store, navigation)) {
            coEvery { hasGiftPayload(any()) } coAnswers { verifyGiftPayload(firstArg()) }
        }
        val vm =
            PasteGiftCardLinkVM(
                navigateToRedeemGiftCard = navigate,
                readClipboardText =
                    mockk<ReadClipboardTextUseCase> { every { this@mockk.invoke() } answers { sample } },
                clearClipboard = clearClipboard,
                navigationRouter = navigation,
                appAccess = appAccess,
                walletAccess = WalletWriteAccess(),
                sourceEntryId = "gift-paste".takeIf { scoped },
            )

        val state: PasteGiftCardLinkState
            get() = vm.state.value

        init {
            scope.backgroundScope.launch { vm.state.collect { } }
            scope.runCurrent()
        }
    }

    private companion object {
        const val LINK_SECRET = "zgift1test"
        const val LINK = "https://gift.zodl.com/#v=1&key=$LINK_SECRET&height=3100000"
        const val OTHER_LINK = "https://gift.zodl.com/#v=1&key=zgift1otherfixture&height=3100000"
    }
}
