package app.gamenative.joycon2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JoyCon2PadTest {

    private fun report(buttons: Long = 0L, lx: Int = 2048, ly: Int = 2048, rx: Int = 2048, ry: Int = 2048) =
        JoyCon2Report(buttons, lx, ly, rx, ry, batteryMillivolts = 3600)

    /** Lets both sticks learn their centre, as a controller at rest does in its first quarter second. */
    private fun restedPad(leftCentre: Pair<Int, Int> = 2048 to 2048, rightCentre: Pair<Int, Int> = 2048 to 2048): JoyCon2Pad {
        val pad = JoyCon2Pad()
        repeat(40) {
            pad.onReport(JoyCon2Side.LEFT, report(lx = leftCentre.first, ly = leftCentre.second))
            pad.onReport(JoyCon2Side.RIGHT, report(rx = rightCentre.first, ry = rightCentre.second))
        }
        return pad
    }

    @Test
    fun faceButtonsMapByPosition() {
        val pad = restedPad()
        pad.onReport(JoyCon2Side.RIGHT, report(JoyCon2Protocol.BTN_B))
        assertTrue("Nintendo B, the bottom button, is Xbox A", pad.state.isPressed(0))
        pad.onReport(JoyCon2Side.RIGHT, report(JoyCon2Protocol.BTN_A))
        assertFalse(pad.state.isPressed(0))
        assertTrue("Nintendo A, the right button, is Xbox B", pad.state.isPressed(1))
        pad.onReport(JoyCon2Side.RIGHT, report(JoyCon2Protocol.BTN_Y))
        assertTrue("Nintendo Y, the left button, is Xbox X", pad.state.isPressed(2))
        pad.onReport(JoyCon2Side.RIGHT, report(JoyCon2Protocol.BTN_X))
        assertTrue("Nintendo X, the top button, is Xbox Y", pad.state.isPressed(3))
    }

    @Test
    fun bothHalvesMergeIntoOnePad() {
        val pad = restedPad()
        pad.onReport(JoyCon2Side.LEFT, report(JoyCon2Protocol.BTN_L or JoyCon2Protocol.BTN_MINUS or JoyCon2Protocol.BTN_LS))
        pad.onReport(JoyCon2Side.RIGHT, report(JoyCon2Protocol.BTN_R or JoyCon2Protocol.BTN_PLUS or JoyCon2Protocol.BTN_RS))
        assertTrue(pad.state.isPressed(4)) // LB
        assertTrue(pad.state.isPressed(5)) // RB
        assertTrue(pad.state.isPressed(6)) // Back
        assertTrue(pad.state.isPressed(7)) // Start
        assertTrue(pad.state.isPressed(8)) // L3
        assertTrue(pad.state.isPressed(9)) // R3
    }

    @Test
    fun aReportFromOneHalfLeavesTheOtherHalfHeld() {
        val pad = restedPad()
        pad.onReport(JoyCon2Side.LEFT, report(JoyCon2Protocol.BTN_L))
        pad.onReport(JoyCon2Side.RIGHT, report(0L))
        assertTrue(pad.state.isPressed(4))
    }

    @Test
    fun zlAndZrAreFullTriggers() {
        val pad = restedPad()
        pad.onReport(JoyCon2Side.LEFT, report(JoyCon2Protocol.BTN_ZL))
        assertEquals(1f, pad.state.triggerL, 0f)
        assertEquals(0f, pad.state.triggerR, 0f)
        pad.onReport(JoyCon2Side.RIGHT, report(JoyCon2Protocol.BTN_ZR))
        assertEquals(1f, pad.state.triggerR, 0f)
    }

    @Test
    fun dpadUsesUpRightDownLeftOrder() {
        val pad = restedPad()
        pad.onReport(JoyCon2Side.LEFT, report(JoyCon2Protocol.BTN_UP or JoyCon2Protocol.BTN_LEFT))
        assertTrue(pad.state.dpad[0])
        assertFalse(pad.state.dpad[1])
        assertFalse(pad.state.dpad[2])
        assertTrue(pad.state.dpad[3])
    }

    @Test
    fun stickUpIsNegativeYAndRightIsPositiveX() {
        val pad = restedPad()
        pad.onReport(JoyCon2Side.LEFT, report(lx = 2048, ly = 3360))
        assertEquals(0f, pad.state.thumbLX, 0.01f)
        assertEquals(-1f, pad.state.thumbLY, 0.01f)
        pad.onReport(JoyCon2Side.RIGHT, report(rx = 3400, ry = 2048))
        assertEquals(1f, pad.state.thumbRX, 0.01f)
        assertEquals(0f, pad.state.thumbRY, 0.01f)
    }

    @Test
    fun stickRestsAtZeroAroundItsOwnCentre() {
        // Rest values measured on real Joy-Con 2s are off the midpoint.
        val pad = restedPad(leftCentre = 2080 to 2157, rightCentre = 2014 to 2022)
        assertEquals(0f, pad.state.thumbLX, 0.001f)
        assertEquals(0f, pad.state.thumbLY, 0.001f)
        assertEquals(0f, pad.state.thumbRX, 0.001f)
        assertEquals(0f, pad.state.thumbRY, 0.001f)
    }

    @Test
    fun eachJoyConUsesItsOwnStickBytes() {
        val pad = restedPad()
        // A left Joy-Con's right-stick bytes are garbage, and the other way round.
        pad.onReport(JoyCon2Side.LEFT, report(lx = 2048, ly = 2048, rx = 0, ry = 4095))
        pad.onReport(JoyCon2Side.RIGHT, report(lx = 4095, ly = 0, rx = 2048, ry = 2048))
        assertEquals(0f, pad.state.thumbLX, 0.001f)
        assertEquals(0f, pad.state.thumbRX, 0.001f)
        assertEquals(0f, pad.state.thumbRY, 0.001f)
    }

    @Test
    fun aProControllerFillsBothHalves() {
        val pad = JoyCon2Pad()
        repeat(40) { pad.onReport(JoyCon2Side.PRO, report()) }
        pad.onReport(
            JoyCon2Side.PRO,
            report(JoyCon2Protocol.BTN_DOWN or JoyCon2Protocol.BTN_B, lx = 900, rx = 3400),
        )
        assertTrue(pad.state.dpad[2])
        assertTrue(pad.state.isPressed(0))
        assertEquals(-1f, pad.state.thumbLX, 0.01f)
        assertEquals(1f, pad.state.thumbRX, 0.01f)
    }

    @Test
    fun aDroppedJoyConReleasesOnlyItsOwnHalf() {
        val pad = restedPad()
        pad.onReport(JoyCon2Side.LEFT, report(JoyCon2Protocol.BTN_L, lx = 900))
        pad.onReport(JoyCon2Side.RIGHT, report(JoyCon2Protocol.BTN_R))
        pad.release(JoyCon2Side.LEFT)
        assertFalse(pad.state.isPressed(4))
        assertEquals(0f, pad.state.thumbLX, 0f)
        assertTrue(pad.state.isPressed(5))
    }
}
