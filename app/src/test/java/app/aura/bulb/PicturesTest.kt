package app.aura.bulb

import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import app.aura.bulb.aura.Linked
import app.aura.bulb.tuya.Alarm
import app.aura.bulb.tuya.Hsv
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensor
import kotlin.math.cos
import kotlin.math.sin

/** Takes the pictures for the README, in the shape of a phone, with the demo bulb. They land in build/shots/readme-*.png. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi")
class PicturesTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val vm by lazy { MainViewModel(app) }

    private fun tick(ms: Long = 2500) { rule.mainClock.advanceTimeBy(ms); rule.waitForIdle() }
    private fun press(text: String) { rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick); tick() }
    private fun shot(name: String) = rule.runOnIdle { savePicture((rule.onRoot().fetchSemanticsNode().root as ViewRootForTest).view, "readme-$name") }

    private fun show(colour: Hsv) {
        rule.mainClock.autoAdvance = false
        vm.demo()
        vm.options { it.copy(name = "Bedroom") }
        vm.colour(colour)
        rule.setContent { App(vm) }
        tick()
    }

    private fun tilt(degrees: Double) {
        val event = SensorEventBuilder.newBuilder().setSensor(accelerometer)
            .setValues(floatArrayOf((-9.8 * sin(Math.toRadians(degrees))).toFloat(), (9.8 * cos(Math.toRadians(degrees))).toFloat(), 0f)).build()
        repeat(30) { shadowOf(app.getSystemService(SensorManager::class.java)).sendSensorEventToListeners(event) }
        tick(3500)
    }
    private val accelerometer = ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER)

    @Test fun home() {
        shadowOf(app.getSystemService(SensorManager::class.java)).addSensor(accelerometer)
        show(Hsv(268f, 0.8f, 0.95f))
        tilt(20.0)
        shot("home")
    }

    @Test fun white() { show(Hsv(30f, 1f, 1f)); vm.white(0.9f, 0.85f); tick(); press("White"); shot("white") }

    @Test fun effects() { show(Hsv(160f, 1f, 1f)); press("Effects"); vm.scene("aurora"); tick(4000); shot("effects") }

    @Test fun maker() { show(Hsv(20f, 1f, 1f)); vm.makeEffect(vm.ui.value.light.scenes.first { it.id == "sunset" }); tick(); shot("maker") }

    @Test fun schedule() {
        show(Hsv(24f, 0.85f, 1f))
        vm.saveAlarm(Alarm(0, hour = 6, minute = 30, days = 0b0011111, does = "sunrise", minutes = 30))
        vm.saveAlarm(Alarm(1, hour = 21, minute = 0, days = 0b1111111, does = "effect", effect = "fireside"))
        vm.saveAlarm(Alarm(2, hour = 23, minute = 15, days = 0b1111111, does = "off"))
        vm.open(Screen.SCHEDULE); tick()
        shot("schedule")
    }

    @Test fun settings() { show(Hsv(205f, 0.8f, 1f)); vm.openSettings(); tick(); shot("settings") }
}
