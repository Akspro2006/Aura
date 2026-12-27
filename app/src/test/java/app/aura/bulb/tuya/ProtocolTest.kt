package app.aura.bulb.tuya

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream

class ProtocolTest {
    private val key = "0123456789abcdef"
    private val id = "testdevice0000000001"

    // Data points exactly as a real SSK-SMW bulb reported them.
    private val reported = JSONObject(
        """{"1":true,"2":"colour","3":234,"5":"d6009d013cffd6","6":"00ff0000000000","7":"ffff500100ff00",
        "8":"ffff8003ff000000ff000000ff000000000000000000","9":"ffff5001ff0000",
        "10":"ffff0505ff000000ff00ffff00ff00ff0000ff000000"}"""
    )

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun readsHeartbeatCapturedFromTheBulb() {
        val f = Frames.read(DataInputStream(hex("000055aa00000000000000090000000c00000000b051ab030000aa55").inputStream()))
        assertEquals(Cmd.HEARTBEAT, f.cmd)
        assertNull(TuyaCodec("3.1", null).decode(f.payload))
    }

    @Test fun frameSurvivesRoundTrip() {
        val f = Frames.read(DataInputStream(Frames.encode(7, Cmd.QUERY, "{}".toByteArray()).inputStream()))
        assertEquals(7, f.seq)
        assertArrayEquals("{}".toByteArray(), f.payload)
    }

    @Test fun controlDecryptsWithTheSameKeyOnBothVersions() {
        for (version in listOf("3.1", "3.3")) {
            val codec = TuyaCodec(version, key)
            val body = codec.control(id, mapOf("1" to false), 1_700_000_000)
            assertTrue(String(body, 0, 3) == version)
            assertEquals(false, JSONObject(codec.decode(body)!!).getJSONObject("dps").getBoolean("1"))
        }
    }

    @Test fun wrongKeyIsReported() {
        val body = TuyaCodec("3.1", key).control(id, mapOf("1" to true), 1)
        assertThrows(UnreadableReply::class.java) { TuyaCodec("3.1", "fedcba9876543210").decode(body) }
    }

    @Test fun parsesRealReport() {
        val s = BulbState().merge(reported)
        assertTrue(s.on)
        assertEquals(Mode.COLOUR, s.mode)
        assertEquals(316f, s.colour.h, 0f)
        assertNull(s.warmth)
        assertEquals(listOf(1, 1, 3, 1, 5), s.scenes.map { it.colours.size })
        assertEquals(listOf(0xff0000, 0x00ff00, 0x0000ff), s.scenes[2].colours)
    }

    @Test fun colourMatchesTheBulbsOwnEncoding() {
        assertEquals("d6009d013cffd6", Hsv.fromDp("d6009d013cffd6")!!.toDp())
        assertEquals("ff00000000ffff", Hsv(0f, 1f, 1f).toDp())
        assertEquals("ff00000000ffff", Hsv(360f, 1f, 1f).toDp())
    }

    @Test fun partialReportKeepsTheRest() {
        val s = BulbState().merge(reported).merge(JSONObject("""{"1":false}"""))
        assertEquals(false, s.on)
        assertEquals(5, s.scenes.size)
        assertEquals(316f, s.colour.h, 0f)
    }

    @Test fun brightnessStaysInTheBulbsRange() {
        assertEquals(25, BulbState.toLevel(-1f))
        assertEquals(255, BulbState.toLevel(2f))
        assertEquals(234, BulbState.toLevel(BulbState.fromLevel(234)))
    }
}
