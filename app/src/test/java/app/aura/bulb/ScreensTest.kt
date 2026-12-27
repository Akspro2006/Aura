package app.aura.bulb

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.hardware.Sensor
import android.hardware.SensorManager
import android.view.View
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import app.aura.bulb.tuya.Alarm
import app.aura.bulb.tuya.Mode
import app.aura.bulb.ui.ColourCheck
import java.io.File
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensor

internal fun savePicture(view: View, name: String) {
    val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    view.draw(Canvas(image))
    val file = File("build/shots/$name.png").apply { parentFile!!.mkdirs() }
    file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
}

/**
 * Drives the real screens in demo mode and saves pictures to build/shots for a visual check.
 * The test screen is tall because performScrollTo never returns while the clock is moved by hand.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h1500dp-xhdpi")
class ScreensTest {
    @get:Rule val rule = createComposeRule()
    private val vm by lazy { MainViewModel(ApplicationProvider.getApplicationContext<Application>()) }

    private fun show(demo: Boolean = true) {
        rule.mainClock.autoAdvance = false // The lamp animates forever, so time is moved by hand.
        if (demo) vm.demo()
        rule.setContent { App(vm) }
        tick()
    }

    private fun tick(ms: Long = 900) = rule.mainClock.advanceTimeBy(ms)

    /** Draws the view directly, because captureToImage waits for a frame that a paused clock never sends. */
    private fun shot(name: String) = rule.runOnIdle {
        val view = (rule.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
        savePicture(view, name)
    }

    @Test fun colourCheckPage() {
        rule.mainClock.autoAdvance = false
        rule.setContent { ColourCheck(UiState(wires = WiresUi(wire = 1, known = mapOf("red" to 0))), vm) }
        tick()
        rule.onNodeWithText("Part 2 of 5").assertIsDisplayed()
        rule.onNodeWithText("Red").assertDoesNotExist()
        shot("colour-check")
    }

    @Test fun bulbSwitchesByTap() {
        show()
        rule.onNodeWithContentDescription("Bulb").assertIsOn()
        shot("home-colour")
        rule.onNodeWithContentDescription("Bulb").performClick()
        tick()
        rule.onNodeWithContentDescription("Bulb").assertIsOff()
        rule.onNodeWithText("Off").assertIsDisplayed()
        shot("home-off")
    }

    @Test fun pullingTheBulbSwitchesItButASmallTugDoesNot() {
        show()
        fun pull(distance: Float) = rule.onNodeWithContentDescription("Bulb").performTouchInput {
            down(center)
            repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(0f, distance / 10)) }
            up()
        }
        pull(50f)
        tick()
        assertTrue(vm.ui.value.light.on)
        pull(300f)
        tick()
        assertEquals(false, vm.ui.value.light.on)
    }

    /** Pretends that the phone is held still, tilted by this many degrees. Its right side is down when they are positive. */
    private fun tilt(degrees: Double) {
        val sensors = shadowOf(ApplicationProvider.getApplicationContext<Application>().getSystemService(SensorManager::class.java))
        val event = SensorEventBuilder.newBuilder().setSensor(accelerometer)
            .setValues(floatArrayOf((-9.8 * sin(Math.toRadians(degrees))).toFloat(), (9.8 * cos(Math.toRadians(degrees))).toFloat(), 0f)).build()
        repeat(30) { sensors.sendSensorEventToListeners(event) }
        tick(3500)
    }

    private val accelerometer = ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER)

    private fun picture() = rule.runOnIdle {
        val view = (rule.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    private fun Bitmap.light(x: Int, y: Int) = getPixel(x, y).let { android.graphics.Color.red(it) + android.graphics.Color.green(it) + android.graphics.Color.blue(it) }

    @Test fun tiltingThePhoneMovesTheLampAndItsLight() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>().getSystemService(SensorManager::class.java)).addSensor(accelerometer)
        show()
        /** How much brighter the wall is on the right than on the left, just under the lamp. */
        fun balance() = picture().let { p -> (100..300 step 20).sumOf { p.light(p.width / 2 + it, 480) - p.light(p.width / 2 - it, 480) } }
        val straight = balance()
        tilt(25.0)
        shot("home-tilted")
        val right = balance()
        tilt(-25.0)
        val left = balance()
        assertTrue("The light should follow the lamp: left $left, straight $straight, right $right", right > straight + 400 && left < straight - 400)
    }

    @Test fun shadowsFallAwayFromTheBulb() {
        show()
        press("White")
        rule.onNodeWithContentDescription("Brightness").performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        tick(2000)
        shot("home-brightest")
        val button = rule.onNodeWithText("Setup").fetchSemanticsNode().boundsInRoot // To the right of the bulb and above it
        val p = picture()
        val y = button.center.y.toInt()
        val near = p.light((button.left - 12).toInt(), y)
        val far = p.light((button.right + 12).toInt(), y)
        assertTrue("Beside the button it should be darker on the far side: near $near, far $far", far < near * 0.8)
        rule.onNodeWithContentDescription("Bulb").performClick()
        tick(2500)
        val dark = picture()
        assertEquals("Without light there is no shadow", dark.light((button.left - 12).toInt(), y), dark.light((button.right + 12).toInt(), y))
    }

    @Test fun whiteBrightness() {
        show()
        rule.onNodeWithText("White").performClick()
        tick()
        rule.onNodeWithContentDescription("Brightness").performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        tick()
        assertEquals(Mode.WHITE, vm.ui.value.light.mode)
        rule.onNodeWithText("White at 50%").assertExists()
        shot("home-white")
    }

    @Test fun colourPadAndFavourites() {
        show()
        rule.onNodeWithContentDescription("Colour picker", substring = true).performTouchInput {
            down(center.copy(x = width * 0.6f, y = 10f)); up()
        }
        tick()
        assertEquals(215f, vm.ui.value.light.colour.h, 3f)
        rule.onNodeWithText("Save this colour").performClick()
        tick()
        rule.onNodeWithText("Remove this colour").assertExists()
        shot("home-colour-controls")
    }

    @Test fun aQuickSwipeOverTheColourPadLeavesTheColourAlone() {
        show()
        val before = vm.ui.value.light.colour
        val pad = rule.onNodeWithContentDescription("Colour picker", substring = true)
        pad.performTouchInput { down(center); repeat(6) { moveBy(androidx.compose.ui.geometry.Offset(2f, -40f), 12) }; up() }
        tick()
        assertEquals(before, vm.ui.value.light.colour)
        pad.performTouchInput { down(center); repeat(6) { moveBy(androidx.compose.ui.geometry.Offset(30f, 4f), 12) }; up() }
        tick()
        assertTrue("Going sideways picks a colour", vm.ui.value.light.colour != before)
        val sideways = vm.ui.value.light.colour
        pad.performTouchInput { down(center.copy(x = 40f)); advanceEventTime(300); moveBy(androidx.compose.ui.geometry.Offset(0f, -60f), 100); up() }
        tick()
        assertTrue("So does moving up or down after resting on it", vm.ui.value.light.colour.h < 60f && vm.ui.value.light.colour != sideways)
    }

    /** Activates it the way a screen reader does, so it also works for options that are scrolled out to the side. */
    private fun press(text: String) { rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick); rule.waitForIdle(); tick(); rule.waitForIdle() }

    /** Moves a page up without waiting for the scroll to settle, which never happens under a hand-moved clock. */
    private fun scroll(by: Float) {
        rule.onNode(hasScrollAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, by) }
        tick()
    }

    @Test fun effects() {
        show()
        press("Effects")
        press("Aurora")
        assertEquals("aurora", vm.ui.value.light.sceneId)
        rule.onNodeWithContentDescription("Speed").performSemanticsAction(SemanticsActions.SetProgress) { it(0.8f) }
        tick()
        assertEquals(0.8f, vm.ui.value.light.extras!!.speed, 0.001f)
        shot("effects")
        scroll(900f)
        shot("effects-more")
    }

    @Test fun makesChangesAndDeletesAnEffect() {
        show()
        press("Effects")
        press("New effect")
        press("Add")
        rule.onNodeWithContentDescription("Colour 3", substring = true).assertIsSelected()
        press("Fireworks")
        rule.onNodeWithContentDescription("Name").performTextInput("Terrace party")
        tick()
        shot("maker")
        press("Save to the bulb")
        val made = vm.ui.value.light.scenes.last()
        assertEquals(listOf("own1", "Terrace party", "burst", "own"), listOf(made.id, made.name, made.motion, made.group))
        assertEquals(3, made.shades.size)
        assertEquals("own1", vm.ui.value.light.sceneId)
        press("Change Terrace party")
        press("Remove")
        press("Save to the bulb")
        assertEquals(2, vm.ui.value.light.scenes.last().shades.size)
        press("Change Terrace party")
        press("Delete this effect")
        press("Tap again to delete")
        assertTrue(vm.ui.value.light.scenes.none { it.group == "own" })
        assertEquals("fireside", vm.ui.value.light.sceneId)
    }

    @Test fun schedule() {
        show()
        vm.open(Screen.SCHEDULE); tick()
        press("Add the first one")
        rule.onNodeWithContentDescription("Monday").performClick()
        rule.onNodeWithContentDescription("Wednesday").performClick()
        tick()
        press("30 min")
        shot("alarm")
        press("Save")
        assertEquals(Screen.SCHEDULE, vm.ui.value.screen)
        assertEquals(Alarm(0, days = 0b101, minutes = 30), vm.ui.value.light.extras!!.alarms.single())
        rule.onNodeWithText("30 minute sunrise, Mon, Wed").assertIsDisplayed()
        press("Add another")
        press("Effect")
        press("Candle")
        press("Save")
        rule.onNodeWithText("Candle, once").assertIsDisplayed()
        shot("schedule")
        rule.onNodeWithText("Candle, once").performClick(); tick()
        press("Delete")
        press("Tap again to delete")
        assertEquals(1, vm.ui.value.light.extras!!.alarms.size)
    }

    private fun shortcutsAreWhole() {
        show()
        shot("shortcuts-${ApplicationProvider.getApplicationContext<Application>().resources.configuration.run { "$screenWidthDp-$fontScale" }}")
        for (word in listOf("Timer", "Schedule", "Music", "Settings")) {
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            rule.onNodeWithText(word).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val text = layouts.single()
            assertTrue("$word is cut off: ${text.size} for ${text.multiParagraph.maxIntrinsicWidth} x ${text.multiParagraph.height}", text.lineCount == 1 && text.size.width + 1 >= text.multiParagraph.maxIntrinsicWidth)
        }
    }

    @Test @Config(sdk = [35], qualifiers = "w384dp-h1300dp-xhdpi") fun shortcutsOnAPhone() = shortcutsAreWhole()
    @Test @Config(sdk = [35], qualifiers = "w384dp-h1300dp-xhdpi", fontScale = 1.15f) fun shortcutsWithBiggerText() = shortcutsAreWhole()
    @Test @Config(sdk = [35], qualifiers = "w360dp-h1300dp-xhdpi", fontScale = 1.3f) fun shortcutsWithLargeText() = shortcutsAreWhole()
    @Test @Config(sdk = [35], qualifiers = "w320dp-h1500dp-xhdpi", fontScale = 1.8f) fun shortcutsWithHugeText() = shortcutsAreWhole()

    @Test fun sleepTimer() {
        show()
        press("Timer")
        press("20 min")
        rule.onNodeWithText("Switches off in 20 minutes").assertIsDisplayed()
        shot("home-timer")
        press("Cancel the timer")
        rule.onNodeWithText("Sleep timer").assertIsDisplayed()
        press("Timer")
        rule.onNodeWithText("Sleep timer").assertDoesNotExist()
    }

    @Test fun whiteFollowsTheDay() {
        show()
        press("White")
        rule.onNodeWithContentDescription("Warmth").assertExists()
        rule.onNodeWithText("Follow the time of day").performClick()
        tick()
        rule.onNodeWithContentDescription("Warmth").assertDoesNotExist()
        assertEquals(true, vm.ui.value.light.extras!!.followsDay)
        shot("home-day")
    }

    @Test fun bulbSettings() {
        show()
        press("Settings")
        rule.onNodeWithContentDescription("Name").performTextInput("Bedroom")
        tick()
        press("Save the name")
        press("On, always bright white")
        press("Wall switch shortcuts")
        press("Soft")
        val e = vm.ui.value.light.extras!!
        assertEquals(listOf("Bedroom", "bright", true, 10), listOf(e.name, e.wake, e.flick, e.fade))
        shot("bulb-settings")
        vm.back(); tick()
        rule.onNodeWithText("Bedroom").assertIsDisplayed()
    }

    @Test fun musicPage() {
        show()
        vm.open(Screen.MUSIC); tick()
        rule.onNodeWithText("Start").assertIsDisplayed()
        shot("music")
    }

    @Test fun voicePage() {
        show()
        rule.onNodeWithText("Google Home and SmartThings").performClick()
        tick()
        rule.onNodeWithText("2. Google Home").assertExists()
        shot("voice")
    }

    @Test fun firstRunAsksToFindTheBulb() {
        show(demo = false)
        rule.onNodeWithText("Find your bulb").assertIsDisplayed()
        shot("find")
    }

    @Test @Config(sdk = [35], qualifiers = "w320dp-h1500dp-xhdpi", fontScale = 1.5f)
    fun smallPhoneWithLargeText() {
        show()
        shot("home-small-large-text")
        rule.onNodeWithText("Effects").assertIsDisplayed()
    }
}
