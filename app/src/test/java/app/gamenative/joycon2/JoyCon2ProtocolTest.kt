package app.gamenative.joycon2

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JoyCon2ProtocolTest {

    private fun bytes(hex: String): ByteArray =
        hex.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()

    /** A 63-byte report with the given buttons and sticks, everything else zero. */
    private fun report(buttons: Long, left: Pair<Int, Int> = 0 to 0, right: Pair<Int, Int> = 0 to 0): ByteArray {
        val data = ByteArray(63)
        for (i in 0..3) data[0x03 + i] = (buttons shr (8 * i)).toByte()
        packStick(data, 0x0A, left)
        packStick(data, 0x0D, right)
        return data
    }

    private fun packStick(data: ByteArray, offset: Int, stick: Pair<Int, Int>) {
        val packed = stick.first or (stick.second shl 12)
        data[offset] = packed.toByte()
        data[offset + 1] = (packed shr 8).toByte()
        data[offset + 2] = (packed shr 16).toByte()
    }

    // The byte strings below are the ones documented in joycon2android's docs/protocol.md.

    @Test
    fun initCommandsMatchTheDocumentedBytes() {
        assertArrayEquals(bytes("0C 91 01 02 00 04 00 00 FF 00 00 00"), JoyCon2Protocol.SELECT_FEATURES)
        assertArrayEquals(bytes("0C 91 01 04 00 04 00 00 FF 00 00 00"), JoyCon2Protocol.ENABLE_FEATURES)
    }

    @Test
    fun playerLedCommandMatchesTheDocumentedBytes() {
        assertArrayEquals(
            bytes("09 91 01 07 00 08 00 00 01 00 00 00 00 00 00 00"),
            JoyCon2Protocol.playerLed(JoyCon2Protocol.LED_PLAYER_1),
        )
    }

    @Test
    fun vibrationCommandMatchesTheDocumentedBytes() {
        assertArrayEquals(
            bytes("0A 91 01 02 00 04 00 00 03 00 00 00"),
            JoyCon2Protocol.vibrationSample(JoyCon2Protocol.VIBRATION_CONNECTED),
        )
    }

    @Test
    fun ledEchoIsRecognised() {
        assertTrue(JoyCon2Protocol.isLedEcho(bytes("09 01 01 07 00 00 00 00")))
        assertFalse(JoyCon2Protocol.isLedEcho(bytes("0A 01 01 02 00 00 00 00")))
        assertFalse(JoyCon2Protocol.isLedEcho(bytes("09 01")))
    }

    @Test
    fun pairingAdvertisementHasAZeroedHostAddress() {
        val pairing = bytes("01 00 03 7E 05 66 20 00 01 00 00 00 00 00 00 00 0F")
        val wake = bytes("01 00 03 7E 05 66 20 00 01 00 09 A7 9A 55 E2 98 0F")
        assertTrue(JoyCon2Protocol.isPairing(pairing))
        assertFalse(JoyCon2Protocol.isPairing(wake))
        assertEquals(JoyCon2Side.RIGHT, JoyCon2Protocol.sideOf(pairing))
    }

    @Test
    fun productIdGivesTheControllerType() {
        assertEquals(JoyCon2Side.LEFT, JoyCon2Protocol.sideOf(bytes("01 00 03 7E 05 67 20 00")))
        assertEquals(JoyCon2Side.RIGHT, JoyCon2Protocol.sideOf(bytes("01 00 03 7E 05 66 20 00")))
        assertEquals(JoyCon2Side.PRO, JoyCon2Protocol.sideOf(bytes("01 00 03 7E 05 69 20 00")))
        assertNull(JoyCon2Protocol.sideOf(bytes("01 00 03 7E 05 73 20 00")))
        assertNull(JoyCon2Protocol.sideOf(bytes("01 00")))
    }

    @Test
    fun shortReportIsRejected() {
        assertNull(JoyCon2Protocol.parse(ByteArray(20), JoyCon2Side.LEFT))
    }

    @Test
    fun buttonsAreReadLittleEndianFromOffset3() {
        val data = report(JoyCon2Protocol.BTN_ZL or JoyCon2Protocol.BTN_UP or JoyCon2Protocol.BTN_MINUS)
        // ZL is the top bit of the fourth byte, Up is 0x02 there, Minus is 0x01 in the third.
        assertEquals(0x82.toByte(), data[0x06])
        assertEquals(0x01.toByte(), data[0x05])
        val parsed = JoyCon2Protocol.parse(data, JoyCon2Side.LEFT)!!
        assertEquals(JoyCon2Protocol.BTN_ZL or JoyCon2Protocol.BTN_UP or JoyCon2Protocol.BTN_MINUS, parsed.buttons)
    }

    @Test
    fun aJoyConKeepsOnlyItsOwnHalfsButtons() {
        val both = report(JoyCon2Protocol.BTN_DOWN or JoyCon2Protocol.BTN_Y)
        assertEquals(JoyCon2Protocol.BTN_DOWN, JoyCon2Protocol.parse(both, JoyCon2Side.LEFT)!!.buttons)
        assertEquals(JoyCon2Protocol.BTN_Y, JoyCon2Protocol.parse(both, JoyCon2Side.RIGHT)!!.buttons)
        assertEquals(
            JoyCon2Protocol.BTN_DOWN or JoyCon2Protocol.BTN_Y,
            JoyCon2Protocol.parse(both, JoyCon2Side.PRO)!!.buttons,
        )
    }

    @Test
    fun sticksUnpackTwo12BitValues() {
        val parsed = JoyCon2Protocol.parse(report(0L, left = 900 to 3360, right = 0xFFF to 0x001), JoyCon2Side.PRO)!!
        assertEquals(900, parsed.leftX)
        assertEquals(3360, parsed.leftY)
        assertEquals(0xFFF, parsed.rightX)
        assertEquals(0x001, parsed.rightY)
    }

    @Test
    fun batteryIsMillivoltsAtOffset0x1F() {
        val data = report(0L)
        data[0x1F] = 0x65
        data[0x20] = 0x0E
        assertEquals(3685, JoyCon2Protocol.parse(data, JoyCon2Side.LEFT)!!.batteryMillivolts)
    }
}
