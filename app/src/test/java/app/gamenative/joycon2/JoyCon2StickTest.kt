package app.gamenative.joycon2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class JoyCon2StickTest {

    private fun rested(centreX: Int = 2048, centreY: Int = 2048): JoyCon2Stick {
        val stick = JoyCon2Stick()
        repeat(30) { stick.update(centreX, centreY) }
        return stick
    }

    @Test
    fun fullTiltIsReachedFromTheFirstReport() {
        val stick = JoyCon2Stick()
        stick.update(2048 + 1250, 2048)
        assertEquals(1f, stick.x, 0f)
    }

    @Test
    fun theOuterTenthCountsAsFullTilt() {
        val stick = rested()
        stick.update(2048 + 1150 * 9 / 10, 2048)
        assertEquals(1f, stick.x, 0.01f)
        stick.update(2048 + 1150 / 2, 2048)
        assertEquals(0.5f / 0.9f, stick.x, 0.01f)
    }

    @Test
    fun diagonalsStayInsideTheUnitCircle() {
        val stick = rested()
        stick.update(2048 + 1150, 2048 + 1150)
        assertEquals(1f, hypot(stick.x, stick.y), 0.001f)
    }

    @Test
    fun aStickHeldOverWhileConnectingIsNotTakenAsTheCentre() {
        val stick = JoyCon2Stick()
        repeat(60) { stick.update(3300, 2048) }
        assertTrue("still reads as pushed right", stick.x > 0.9f)
    }

    @Test
    fun centreIsLearnedOnceThenFrozen() {
        val stick = rested(centreX = 2100)
        repeat(60) { stick.update(2300, 2048) }
        assertTrue("a later still position is a deliberate tilt", stick.x > 0.1f)
    }

    @Test
    fun aWiderPushWidensTheSpan() {
        val stick = rested()
        stick.update(2048 - 1300, 2048)
        assertEquals(-1f, stick.x, 0f)
        stick.update(2048 - 650, 2048)
        assertEquals(-0.5f / 0.9f, stick.x, 0.01f)
    }
}
