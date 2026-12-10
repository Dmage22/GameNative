package app.gamenative.joycon2

import com.winlator.inputcontrols.GamepadState

/**
 * Merges a left and a right Joy-Con 2 (or one Pro Controller) into a single Xbox-style [GamepadState].
 *
 * Face buttons map by position, as PC games expect: the bottom button (Nintendo B) is Xbox A.
 * Not thread-safe; the session calls it from one thread.
 */
class JoyCon2Pad {
    private var leftButtons = 0L
    private var rightButtons = 0L
    private val leftStick = JoyCon2Stick()
    private val rightStick = JoyCon2Stick()

    val state = GamepadState()

    fun onReport(side: JoyCon2Side, report: JoyCon2Report) {
        when (side) {
            JoyCon2Side.LEFT -> {
                leftButtons = report.buttons
                leftStick.update(report.leftX, report.leftY)
            }
            JoyCon2Side.RIGHT -> {
                rightButtons = report.buttons
                rightStick.update(report.rightX, report.rightY)
            }
            JoyCon2Side.PRO -> {
                leftButtons = report.buttons and JoyCon2Protocol.LEFT_JOYCON_BUTTONS
                rightButtons = report.buttons and JoyCon2Protocol.RIGHT_JOYCON_BUTTONS
                leftStick.update(report.leftX, report.leftY)
                rightStick.update(report.rightX, report.rightY)
            }
        }
        refresh()
    }

    /** A controller dropped: let go of everything it held. */
    fun release(side: JoyCon2Side) {
        if (side != JoyCon2Side.RIGHT) {
            leftButtons = 0L
            leftStick.reset()
        }
        if (side != JoyCon2Side.LEFT) {
            rightButtons = 0L
            rightStick.reset()
        }
        refresh()
    }

    private fun refresh() {
        val buttons = leftButtons or rightButtons
        state.setPressed(IDX_A, buttons has JoyCon2Protocol.BTN_B)
        state.setPressed(IDX_B, buttons has JoyCon2Protocol.BTN_A)
        state.setPressed(IDX_X, buttons has JoyCon2Protocol.BTN_Y)
        state.setPressed(IDX_Y, buttons has JoyCon2Protocol.BTN_X)
        state.setPressed(IDX_L1, buttons has JoyCon2Protocol.BTN_L)
        state.setPressed(IDX_R1, buttons has JoyCon2Protocol.BTN_R)
        state.setPressed(IDX_SELECT, buttons has JoyCon2Protocol.BTN_MINUS)
        state.setPressed(IDX_START, buttons has JoyCon2Protocol.BTN_PLUS)
        state.setPressed(IDX_L3, buttons has JoyCon2Protocol.BTN_LS)
        state.setPressed(IDX_R3, buttons has JoyCon2Protocol.BTN_RS)
        state.setPressed(IDX_L2, buttons has JoyCon2Protocol.BTN_ZL)
        state.setPressed(IDX_R2, buttons has JoyCon2Protocol.BTN_ZR)
        state.triggerL = if (buttons has JoyCon2Protocol.BTN_ZL) 1f else 0f
        state.triggerR = if (buttons has JoyCon2Protocol.BTN_ZR) 1f else 0f

        // GamepadState's order: up, right, down, left.
        state.dpad[0] = buttons has JoyCon2Protocol.BTN_UP
        state.dpad[1] = buttons has JoyCon2Protocol.BTN_RIGHT
        state.dpad[2] = buttons has JoyCon2Protocol.BTN_DOWN
        state.dpad[3] = buttons has JoyCon2Protocol.BTN_LEFT

        // The controller's Y grows upwards; GamepadState's grows downwards, like Android's.
        state.thumbLX = leftStick.x
        state.thumbLY = -leftStick.y
        state.thumbRX = rightStick.x
        state.thumbRY = -rightStick.y
    }

    private infix fun Long.has(mask: Long): Boolean = this and mask != 0L

    // GamepadState's button bits, the same numbers as ExternalController.IDX_BUTTON_*.
    private companion object {
        const val IDX_A = 0
        const val IDX_B = 1
        const val IDX_X = 2
        const val IDX_Y = 3
        const val IDX_L1 = 4
        const val IDX_R1 = 5
        const val IDX_SELECT = 6
        const val IDX_START = 7
        const val IDX_L3 = 8
        const val IDX_R3 = 9
        const val IDX_L2 = 10
        const val IDX_R2 = 11
    }
}
