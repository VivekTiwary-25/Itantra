package com.chmod777.itantra

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chmod777.itantra.identity.TrustMethod
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.network.ItantraNetwork
import com.chmod777.itantra.rules.ClockStyle
import com.chmod777.itantra.rules.ContactAlertSettings
import com.chmod777.itantra.rules.ContactSound
import com.chmod777.itantra.rules.DayWindow
import com.chmod777.itantra.rules.SetupProgress
import com.chmod777.itantra.service.AlertCenter
import com.chmod777.itantra.service.NetworkingRuntime
import com.chmod777.itantra.ui.app.ContactPage
import com.chmod777.itantra.ui.app.ContactSoundPage
import com.chmod777.itantra.ui.app.HoursRow
import com.chmod777.itantra.ui.app.ITantraApp
import com.chmod777.itantra.ui.app.ItantraTheme
import com.chmod777.itantra.ui.app.Route
import com.chmod777.itantra.ui.app.SetupDoneCard
import com.chmod777.itantra.ui.app.SetupMemory
import com.chmod777.itantra.ui.app.SetupRing
import com.chmod777.itantra.ui.app.SwipeBack
import com.chmod777.itantra.ui.app.TimeDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The four screens decided on 26 December. Makes no sound: every preview is only counted. */
@RunWith(AndroidJUnit4::class)
class ContactScreensInstrumentedTest {
    @get:Rule val screen = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Before
    fun start() = ItantraNetwork.init(InstrumentationRegistry.getInstrumentation().targetContext)

    private fun asha(name: String = "Asha", how: TrustMethod = TrustMethod.QR_VERIFIED) =
        TrustedContact(ByteArray(16) { 1 }, name, ByteArray(32), ByteArray(32), "", 0, how, 0, realApp = true)

    @Test
    fun theContactPageHasEverythingAboutOnePerson() {
        val done = mutableListOf<String>()
        // Two contacts with the same key count as equal, whatever their names are.
        var contact by mutableStateOf(asha(), neverEqualPolicy())
        screen.setContent {
            ItantraTheme {
                ContactPage(
                    contact, ContactAlertSettings(ContactSound.RING, ringIfSerious = true), onRename = { done += "name $it"; contact = asha(it) }, onMessage = { done += "message" },
                    onCall = { done += "call" }, onSounds = { done += "sounds" }, onBlock = { done += "block" }, onDelete = { done += "delete" }, onBack = {}
                )
            }
        }
        screen.onNodeWithText("Verified").assertIsDisplayed()
        screen.onNodeWithText("Ring loudly. Rings like an alarm if it sounds serious.").assertIsDisplayed()
        screen.onNode(hasSetTextAction()).performTextReplacement("Asha at home")
        screen.onNodeWithText("SAVE").performClick()
        screen.onNodeWithText("SAVE").assertDoesNotExist()
        screen.onNodeWithText("Message").performClick()
        screen.onNodeWithText("Talk live").performClick()
        screen.onNodeWithText("Sound").performClick()
        // Blocking and deleting ask first.
        screen.onNodeWithText("Block").performScrollTo().performClick()
        screen.onNodeWithText("Cancel").performClick()
        screen.onNodeWithText("Delete").performScrollTo().performClick()
        screen.onNodeWithText("Keep").performClick()
        assertEquals(listOf("name Asha at home", "message", "call", "sounds"), done)
    }

    @Test
    fun aNewNameIsSeenAtOnceOnThePageAndInTheList() {
        NetworkingRuntime.database.upsert(asha())
        val stack = mutableStateListOf<Route>(Route.Main)
        try {
            screen.setContent { ItantraTheme { ITantraApp(stack) } }
            screen.waitForIdle()
            screen.runOnIdle { while (stack.size > 1) stack.removeAt(stack.lastIndex); stack.add(Route.Settings); stack.add(Route.Contact("01".repeat(16))) }
            screen.onNode(hasSetTextAction()).performTextReplacement("Asha at home")
            screen.onNodeWithText("SAVE").performClick()
            screen.onNodeWithText("SAVE").assertDoesNotExist()
            screen.runOnIdle { stack.removeAt(stack.lastIndex) }
            screen.onNodeWithText("Asha at home").performScrollTo().assertIsDisplayed()
        } finally {
            NetworkingRuntime.database.remove(ByteArray(16) { 1 })
        }
    }

    @Test
    fun aTapPlaysTheSoundAlsoWhenItIsChosenAlready() {
        val played = mutableListOf<ContactSound>()
        var settings by mutableStateOf(ContactAlertSettings())
        screen.setContent { ItantraTheme { ContactSoundPage("Asha", settings, { settings = it }, { played += it }, {}, {}, twelveHour = false, testRing = {}) } }
        screen.onNodeWithText("Small chime").performClick()
        screen.onNodeWithText("Small chime").performClick()
        screen.onNodeWithText("Read aloud").performClick()
        screen.onNodeWithText("Vibrate").performClick()
        screen.onNodeWithText("Ring loudly").performClick()
        assertEquals(listOf(ContactSound.CHIME, ContactSound.CHIME, ContactSound.READ_ALOUD, ContactSound.VIBRATE, ContactSound.RING), played)
        assertEquals(ContactSound.RING, settings.sound)
        screen.onNodeWithText("At certain hours").performScrollTo()
        assertNull(settings.priorityHours)
    }

    @Test
    fun theWheelsSetATimeInBothClocks() {
        var hours by mutableStateOf(DayWindow(22 * 60, 7 * 60))
        var twelve by mutableStateOf(false)
        screen.setContent { ItantraTheme { Column { HoursRow(hours, twelve) { hours = it } } } }
        screen.onNodeWithText("9 hours, until the next day").assertIsDisplayed()
        screen.onNodeWithText("From 22:00").performClick()
        screen.onNodeWithContentDescription("Hour, second digit").performScrollToIndex(3)
        screen.waitForIdle()
        screen.onNodeWithContentDescription("Minutes, first digit").performScrollToIndex(4)
        screen.waitForIdle()
        screen.onNodeWithText("Set").performClick()
        assertEquals(DayWindow(23 * 60 + 40, 7 * 60), hours)
        screen.runOnIdle { twelve = true }
        screen.onNodeWithText("From 11:40 PM").assertIsDisplayed()
        screen.onNodeWithText("to 7:00 AM").performClick()
        screen.onNodeWithText("PM").performClick()
        screen.onNodeWithText("Set").performClick()
        assertEquals(19 * 60, hours.toMinute)
    }

    @Test
    fun aFlickOfAWheelStopsOnADigit() {
        var set = -1
        screen.setContent { ItantraTheme { TimeDialog("From", 0, false, { set = it }, {}) } }
        screen.onNodeWithContentDescription("Minutes, second digit").performTouchInput { down(center); moveBy(Offset(0f, -height / 2.2f)); up() }
        screen.waitForIdle()
        screen.onNodeWithText("Set").performClick()
        assertEquals("only minutes from 1 to 9 can come out", true, set in 1..9)
    }

    @Test
    fun aSwipeFromTheEdgeGoesBackAndNothingElseDoes() {
        var left = 0
        screen.setContent { SwipeBack(true, Modifier.fillMaxSize().testTag("page"), systemDoesIt = false) { BackHandler { left++ }; Box(Modifier.fillMaxSize()) } }
        val page = screen.onNodeWithTag("page")
        page.performTouchInput { down(Offset(4f, centerY)); repeat(6) { moveBy(Offset(50.dp.toPx() / 2, 0f), 16) }; up() }
        assertEquals(1, left)
        // Too short, from the middle, and up and down.
        page.performTouchInput { down(Offset(4f, centerY)); moveBy(Offset(30.dp.toPx(), 0f)); up() }
        page.performTouchInput { down(center); moveBy(Offset(150.dp.toPx(), 0f)); up() }
        page.performTouchInput { down(Offset(4f, centerY)); moveBy(Offset(0f, 60.dp.toPx())); moveBy(Offset(150.dp.toPx(), 0f)); up() }
        assertEquals(1, left)
    }

    @Test
    fun aButtonHeldAtTheEdgeKeepsItsFinger() {
        var left = 0
        var held = false
        screen.setContent {
            SwipeBack(true, Modifier.fillMaxSize(), systemDoesIt = false) {
                BackHandler { left++ }
                Box(Modifier.fillMaxSize().testTag("button").pointerInput(Unit) { detectTapGestures(onLongPress = { held = true }) })
            }
        }
        screen.onNodeWithTag("button").performTouchInput { down(Offset(4f, centerY)); advanceEventTime(900); moveBy(Offset(150.dp.toPx(), 0f)); up() }
        assertEquals(0, left)
        assertEquals(true, held)
    }

    @Test
    fun aHalfWrittenMessageIsStillAskedAboutAfterASwipe() {
        val stack = mutableStateListOf<Route>(Route.Main)
        screen.setContent { ItantraTheme { SwipeBack(true, Modifier.fillMaxSize().testTag("page"), systemDoesIt = false) { ITantraApp(stack) } } }
        screen.waitForIdle()
        screen.runOnIdle { while (stack.size > 1) stack.removeAt(stack.lastIndex); stack.add(Route.NewMessage) }
        screen.onNode(hasSetTextAction()).performTextReplacement("do not lose this")
        screen.onNodeWithTag("page").performTouchInput { down(Offset(4f, centerY / 2)); repeat(6) { moveBy(Offset(25.dp.toPx(), 0f), 16) }; up() }
        screen.onNodeWithText("Discard this message?").assertIsDisplayed()
        assertEquals(Route.NewMessage, stack.last())
        screen.onNodeWithText("Keep editing").performClick()
        screen.onNodeWithText("do not lose this").assertIsDisplayed()
    }

    @Test
    fun theChoiceOfClockIsKept() {
        val before = AlertCenter.settings.clockStyle.value
        AlertCenter.settings.setClockStyle(ClockStyle.H12)
        assertEquals(ClockStyle.H12, com.chmod777.itantra.service.AlertSettings(InstrumentationRegistry.getInstrumentation().targetContext).clockStyle.value)
        AlertCenter.settings.setClockStyle(before)
    }

    @Test
    fun theSetupRingOpensSetupAndTheFinalCardCloses() {
        var progress by mutableStateOf<SetupProgress?>(SetupProgress(66, SetupProgress.Color.AMBER))
        var opened = 0
        var seen = 0
        screen.setContent { ItantraTheme { Column { progress?.let { SetupRing(it, { opened++ }); if (it.complete) SetupDoneCard({ seen++; progress = null }) } } } }
        screen.onNodeWithContentDescription("Setup is 66 percent done").performClick()
        assertEquals(1, opened)
        screen.onNodeWithText("All setup requirements are complete").assertDoesNotExist()
        screen.runOnIdle { progress = SetupProgress(100, SetupProgress.Color.GREEN) }
        screen.onNodeWithText("All setup requirements are complete").assertIsDisplayed()
        screen.onNodeWithContentDescription("Close").performClick()
        screen.onNodeWithText("All setup requirements are complete").assertDoesNotExist()
        assertEquals("closing it and leaving it are both seen", true, seen >= 1)
    }

    @Test
    fun theFinalCardIsRememberedAsSeen() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val done = SetupProgress(100, SetupProgress.Color.GREEN)
        SetupMemory(app).cardShows(SetupProgress(50, SetupProgress.Color.RED))
        assertEquals(true, SetupMemory(app).cardShows(done))
        SetupMemory(app).cardSeen()
        assertEquals(false, SetupMemory(app).cardShows(done))
    }
}
