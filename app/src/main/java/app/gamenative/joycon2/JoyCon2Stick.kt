package app.gamenative.joycon2

import kotlin.math.hypot

/**
 * Turns one stick's raw 12-bit readings into -1..1 per axis.
 *
 * The raw values neither span 0..4095 nor rest at the midpoint, and both differ per controller: rest was
 * measured around 2014..2157 and full travel about 1250 either side. So the centre is learned from the first
 * still window and each direction scales by its own span, which only widens. The outer tenth counts as full
 * tilt. Ported from JoeGeC/joycon2android (GPL-3.0), StickCalibrator and StickRim.
 */
class JoyCon2Stick {
    private val axisX = Axis()
    private val axisY = Axis()

    var x = 0f
        private set
    var y = 0f
        private set

    /** [rawY] grows upwards, and so does [y]. */
    fun update(rawX: Int, rawY: Int) {
        val dx = axisX.lean(rawX)
        val dy = axisY.lean(rawY)
        val radius = hypot(dx, dy)
        if (radius == 0f) {
            x = 0f
            y = 0f
            return
        }
        val scale = minOf(radius / FULL_TILT_RADIUS, 1f) / radius
        x = (dx * scale).coerceIn(-1f, 1f)
        y = (dy * scale).coerceIn(-1f, 1f)
    }

    fun reset() {
        x = 0f
        y = 0f
    }

    private class Axis {
        private var centre = MIDPOINT
        private var centreLearned = false
        private var below = SEED_HALF_SPAN
        private var above = SEED_HALF_SPAN

        private var count = 0
        private var sum = 0L
        private var min = 0
        private var max = 0

        fun lean(raw: Int): Float {
            learnCentre(raw)
            val delta = raw - centre
            return when {
                delta > 0 -> {
                    if (delta > above) above = delta
                    delta.toFloat() / above
                }
                delta < 0 -> {
                    if (-delta > below) below = -delta
                    delta.toFloat() / below
                }
                else -> 0f
            }
        }

        // A stick held at full tilt is still too, so the centre is taken once and then frozen.
        private fun learnCentre(raw: Int) {
            if (centreLearned) return
            if (count == 0) {
                min = raw
                max = raw
            } else {
                if (raw < min) min = raw
                if (raw > max) max = raw
            }
            sum += raw
            count++
            if (count < REST_WINDOW) return
            if (max - min <= MAX_REST_SPREAD && sum / count in REST_RANGE) {
                centre = (sum / count).toInt()
                centreLearned = true
            }
            count = 0
            sum = 0
        }
    }

    private companion object {
        const val MIDPOINT = 2048

        // About a quarter second of reports.
        const val REST_WINDOW = 30
        const val MAX_REST_SPREAD = 32

        // A stick held over while connecting is still as well, so only a window near the middle is a centre.
        val REST_RANGE = 1648L..2448L

        // Just under the smallest travel measured (~1180), so full tilt is reached from the first report.
        const val SEED_HALF_SPAN = 1150

        const val FULL_TILT_RADIUS = 0.9f
    }
}
