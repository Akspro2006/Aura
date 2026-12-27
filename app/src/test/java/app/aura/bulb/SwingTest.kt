package app.aura.bulb

import app.aura.bulb.ui.Swing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/** The lamp has to move like a real one, and come to rest so that it doesn't use the battery. */
class SwingTest {
    private val swing = Swing()

    private fun run(seconds: Float, each: (Int) -> Unit = {}) = repeat((seconds * 60).toInt()) { each(it); swing.step(1 / 60f) }

    /** At rest an accelerometer points up, so with the right side of the phone down it points to the left of the screen. */
    @Test fun hangsTowardsTheLowerSide() {
        run(6f) { swing.feel(right = -4.9f, up = 8.5f, out = 0f) }
        assertTrue("${swing.angle}", swing.angle in -30f..-20f) // Negative is to the right
        run(6f) { swing.feel(right = 4.9f, up = 8.5f, out = 0f) }
        assertTrue("${swing.angle}", swing.angle in 20f..30f)
    }

    @Test fun hangsStraightOnATableAndWhenHeldNormally() {
        for ((up, out) in listOf(0f to 9.8f, 9.8f to 0f, 6.9f to 6.9f, 5f to -8.4f)) {
            run(6f) { swing.feel(0f, up, out) }
            assertEquals(0f, swing.angle, 0.3f)
            assertEquals(0f, swing.pull, 0.3f)
            assertTrue(swing.still)
        }
    }

    @Test fun swingsBackAndForthAfterAPushAndThenRests() {
        swing.push(120f)
        var turns = 0
        var before = 1f
        run(10f) { if (swing.angle * before < 0) turns++; if (swing.angle != 0f) before = swing.angle }
        assertTrue("It crossed the middle $turns times", turns in 4..24)
        assertTrue(swing.still)
        assertEquals(0f, swing.angle, 0.3f)
    }

    @Test fun shakingNeverThrowsItOutOfView() {
        val hand = Random(7)
        var furthest = 0f
        run(20f) {
            swing.feel(hand.nextFloat() * 80 - 40, hand.nextFloat() * 80 - 40, hand.nextFloat() * 80 - 40)
            assertTrue("${swing.angle} ${swing.pull}", abs(swing.angle) <= Swing.MOST && swing.pull in -14f..Swing.LONGEST && !swing.turning.isNaN())
            furthest = maxOf(furthest, abs(swing.angle))
        }
        assertTrue("It hardly moved: $furthest", furthest > 5f)
    }

    @Test fun aLongPauseDoesNotMakeItJump() {
        swing.push(120f)
        swing.step(30f)
        assertTrue(abs(swing.angle) < 10f)
    }

    @Test fun followsTheFingerAndSwingsOnWhenLetGo() {
        swing.hold()
        repeat(5) { swing.drag(3f, 4f, 1 / 60f) }
        assertEquals(15f, swing.angle, 0.01f)
        assertEquals(20f, swing.pull, 0.01f)
        run(1f)
        assertEquals("It stays under the finger", 15f, swing.angle, 0.01f)
        swing.release()
        assertFalse(swing.still)
        run(0.1f)
        assertTrue("It carries on in the direction of the throw: ${swing.angle}", swing.angle > 15f)
        run(8f)
        assertTrue(swing.still)
    }

    @Test fun aHandThatIsNeverQuiteStillOnlyMakesItSwayALittle() {
        val hand = Random(3)
        run(10f) {
            swing.feel(hand.nextFloat() * 0.6f - 0.3f, 7f + hand.nextFloat() * 0.4f, 7f)
            assertTrue("${swing.angle} ${swing.pull}", abs(swing.angle) < 2.5f && abs(swing.pull) < 4f)
        }
    }
}
