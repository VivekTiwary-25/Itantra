package com.chmod777.itantra

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chmod777.itantra.live.LiveState
import com.chmod777.itantra.network.ItantraNetwork
import com.chmod777.itantra.rules.LongRangeSupport
import com.chmod777.itantra.rules.TestRing
import com.chmod777.itantra.service.Experiments
import com.chmod777.itantra.session.SessionFaultInjection
import com.chmod777.itantra.sos.SosChatLine
import com.chmod777.itantra.transport.ble.longRangeSupport
import com.chmod777.itantra.ui.app.Direction
import com.chmod777.itantra.ui.app.ExperimentalScreen
import com.chmod777.itantra.ui.app.ITantraApp
import com.chmod777.itantra.ui.app.ItantraTheme
import com.chmod777.itantra.ui.app.LiveScreen
import com.chmod777.itantra.ui.app.MessageEditor
import com.chmod777.itantra.ui.app.MessageMode
import com.chmod777.itantra.ui.app.Route
import com.chmod777.itantra.ui.app.SendOverlay
import com.chmod777.itantra.ui.app.SetupScreen
import com.chmod777.itantra.ui.app.SosChatScreen
import com.chmod777.itantra.ui.app.StoppedStrip
import com.chmod777.itantra.ui.app.TestRingRow
import com.chmod777.itantra.ui.app.UiMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What the first hand test found on the screens (26 December). Sends nothing and makes no sound. */
@RunWith(AndroidJUnit4::class)
class ScreensInstrumentedTest {
    @get:Rule val screen = createComposeRule()

    private fun scrolled(): Float =
        screen.onAllNodes(hasScrollAction()).fetchSemanticsNodes().first().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange].value()

    @Test
    fun theLineWithTheCursorIsSeenWhenTheKeyboardTakesRoom() {
        val text = (1..30).joinToString("\n") { "line $it" }
        var room by mutableStateOf(700.dp)
        var field by mutableStateOf(TextFieldValue(text, TextRange(text.length)))
        screen.setContent { ItantraTheme { Column { MessageEditor(field, { field = it }, "", Modifier.height(room).width(300.dp)) } } }
        screen.waitForIdle()
        val open = scrolled()
        room = 200.dp
        screen.waitForIdle()
        val density = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        assertTrue("the end moved up with the keyboard: $open, ${scrolled()}", scrolled() >= open + 450 * density)
        // The cursor goes to the top, and later words arrive at the end: the cursor's line stays.
        field = TextFieldValue(text, TextRange(0))
        screen.waitForIdle()
        assertEquals(0f, scrolled())
        field = TextFieldValue("$text\nmore", TextRange(0))
        screen.waitForIdle()
        assertEquals(0f, scrolled())
        // Dictated words at the end.
        field = TextFieldValue("$text\nmore\nand more", TextRange(text.length + 14))
        screen.waitForIdle()
        assertTrue(scrolled() > open)
    }

    @Before
    fun start() = ItantraNetwork.init(InstrumentationRegistry.getInstrumentation().targetContext)

    @Test
    fun homeSaysThatThePhoneStoppedITantraAndHelps() {
        var fixed = 0
        var seen = 0
        screen.setContent { ItantraTheme { StoppedStrip("This phone stopped iTantra in the background.", onFix = { fixed++ }, onSeen = { seen++ }) } }
        screen.onNodeWithText("FIX THIS").performClick()
        screen.onNodeWithText("NOT NOW").performClick()
        assertEquals(1 to 1, fixed to seen)
    }

    @Test
    fun theFullTestLogIsOneFileThatAnotherAppMayReadAndHasNothingPrivate() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val metrics = com.chmod777.itantra.service.NetworkingRuntime.metrics
        metrics.record("test_event", mapOf("ms" to 7, "text" to "SECRETWORD", "cause" to "node 1d9b32465229aabb gone"))
        val file = com.chmod777.itantra.service.FullTestLog.write(app)
        val uri = androidx.core.content.FileProvider.getUriForFile(app, app.packageName + ".files", file)
        val lines = java.util.zip.ZipInputStream(app.contentResolver.openInputStream(uri)!!).use { zip ->
            assertEquals("iTantra-test-log.jsonl", zip.nextEntry!!.name)
            zip.bufferedReader().readLines()
        }
        val mine = lines.single { it.contains("\"test_event\"") }
        assertTrue(mine, mine.contains("\"ms\":7") && !mine.contains("SECRETWORD") && !mine.contains("1d9b32465229aabb"))
        assertTrue(lines.any { it.startsWith("{\"phone\":") })
        lines.forEach { org.json.JSONObject(it) }
    }

    @Test
    fun everySetupCardIsThereOnce() {
        screen.setContent { ItantraTheme { SetupScreen(onDone = {}) } }
        screen.waitForIdle()
        for (title in listOf("Nearby phones", "Notifications", "Work with the screen off", "Microphone", "Ring over a locked screen", "Start by itself", "TEST RING")) {
            assertTrue(title, screen.onAllNodesWithText(title).fetchSemanticsNodes().size <= 1)
        }
        screen.onNodeWithText("TEST RING").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theTestRingCountsDownAndCanBeUsedAgain() {
        var step by mutableStateOf<TestRing.Step>(TestRing.Step.Ready)
        var asked = 0
        screen.setContent { ItantraTheme { TestRingRow(step) { asked++ } } }
        screen.onNodeWithText("TEST RING").performClick()
        for (left in 5 downTo 1) {
            step = TestRing.Step.Counting(left)
            screen.onNodeWithText("$left").assertIsDisplayed()
            screen.onNodeWithText("Lock your phone now.").assertIsDisplayed()
        }
        step = TestRing.Step.Ringing
        screen.waitForIdle()
        step = TestRing.Step.Ready
        screen.onNodeWithText("TEST RING").assertIsEnabled().performClick()
        assertEquals(2, asked)
    }

    @Test
    fun aPhoneWithoutLongRangeSaysSoAndItsSwitchCannotBeUsed() {
        val before = Experiments.nameHints.on.value
        SessionFaultInjection.longRange = SessionFaultInjection.LongRangeFault.CANNOT
        try {
            screen.setContent { ItantraTheme { ExperimentalScreen(emptyList(), onBack = {}) } }
            screen.waitForIdle()
            // In the order of the page: long range, high power, name hints.
            val switches = screen.onAllNodes(isToggleable()).assertCountEquals(3)
            // With Bluetooth off no phone can tell.
            if (longRangeSupport(InstrumentationRegistry.getInstrumentation().targetContext) == LongRangeSupport.NO) {
                screen.onNodeWithText("This phone cannot do it.").assertIsDisplayed()
                switches[0].assertIsNotEnabled()
            }
            switches[2].assertIsEnabled().performClick()
            screen.waitForIdle()
            assertEquals(!before, Experiments.nameHints.on.value)
        } finally {
            SessionFaultInjection.longRange = SessionFaultInjection.LongRangeFault.NONE
            Experiments.nameHints.set(before)
        }
    }

    @Test
    fun anSosChatLineIsPlayedByATapAndNeverByItself() {
        val played = ArrayList<String>()
        var lines by mutableStateOf(listOf(SosChatLine(false, "en", "I am behind the school", 1_000)))
        screen.setContent {
            ItantraTheme {
                SosChatScreen("Helping", null, null, lines, "", {}, {}, {}, {}, {}, {}, listening = false, onPlay = { played += it.text })
            }
        }
        screen.waitForIdle()
        lines = lines + SosChatLine(false, "en", "Two of us", 2_000, 1)
        screen.waitForIdle()
        assertEquals(emptyList<String>(), played)
        screen.onAllNodesWithContentDescription("Play")[1].performClick()
        assertEquals(listOf("Two of us"), played)
    }

    @Test
    fun goingBackReturnsToTheSamePlace() {
        val stack = mutableStateListOf<Route>(Route.Main, Route.Settings)
        screen.setContent { ItantraTheme { ITantraApp(stack) } }
        screen.waitForIdle()
        // A new phone is asked for its permissions first.
        screen.runOnIdle { while (stack.last() != Route.Settings) stack.removeAt(stack.lastIndex) }
        screen.onAllNodes(hasScrollAction()).fetchSemanticsNodes()
        screen.onNodeWithText("Setup").performScrollTo()
        screen.waitForIdle()
        val before = scrolled()
        assertTrue("the page is long enough to scroll", before > 0)
        screen.runOnIdle { stack.add(Route.Blocked) }
        screen.waitForIdle()
        screen.runOnIdle { stack.removeAt(stack.lastIndex) }
        screen.waitForIdle()
        assertEquals(before, scrolled())
        // Left for good, it starts at the top the next time.
        screen.runOnIdle { stack.removeAt(stack.lastIndex) }
        screen.waitForIdle()
        screen.runOnIdle { stack.add(Route.Settings) }
        screen.waitForIdle()
        assertEquals(0f, scrolled())
    }

    @Test
    fun afterARestartITantraIsAskedAmongTheFirst() {
        val app = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        for (action in listOf(android.content.Intent.ACTION_LOCKED_BOOT_COMPLETED, android.content.Intent.ACTION_BOOT_COMPLETED)) {
            val found = app.packageManager.queryBroadcastReceivers(android.content.Intent(action).setPackage(app.packageName), android.content.pm.PackageManager.MATCH_DIRECT_BOOT_AWARE)
            assertEquals(action, listOf(999), found.map { it.priority })
            assertTrue(found.single().activityInfo.directBootAware)
        }
    }

    @Test
    fun theSendAnimationIsShort() {
        var done = false
        screen.mainClock.autoAdvance = false
        screen.setContent { ItantraTheme { SendOverlay(MessageMode.NORMAL, "Sent to Asha") { done = true } } }
        screen.mainClock.advanceTimeBy(300)
        assertEquals("the tick can be seen", false, done)
        screen.mainClock.advanceTimeBy(400)
        assertEquals("over within 0.7 s", true, done)
    }

    @Test
    fun aSentenceThatCameLateIsShownWithItsTime() {
        fun said(id: String, words: String) = UiMessage(id, Direction.INCOMING, "Asha", "0a", true, words, MessageMode.NORMAL, 1_000_000, false, "en", null)
        val open = LiveState.Open("0a", "1", 0, 0)
        screen.setContent {
            ItantraTheme {
                LiveScreen(open, "Asha", true, null, listOf(said("b", "I am at the gate"), said("a", "Are you coming?")), mapOf("a" to 1_000_000L), true, {}, false, null, {}, {}, {}, null, {})
            }
        }
        screen.onNodeWithText("I am at the gate").assertIsDisplayed()
        screen.onNodeWithText("Are you coming?").assertIsDisplayed()
        val at = android.text.format.DateFormat.getTimeFormat(InstrumentationRegistry.getInstrumentation().targetContext).format(1_000_000L)
        assertEquals(1, screen.onAllNodesWithText("Said at $at. It came late, so it was not spoken.").fetchSemanticsNodes().size)
    }
}
