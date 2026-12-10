package app.gamenative.joycon2

/**
 * Nintendo Switch 2 controller wire format over Bluetooth LE. Pure Kotlin so it runs in unit tests.
 *
 * Values are ported from JoeGeC/joycon2android (GPL-3.0), docs/protocol.md.
 */
enum class JoyCon2Side { LEFT, RIGHT, PRO }

/** One decoded 63-byte input report. Sticks are raw 12-bit values. */
class JoyCon2Report(
    val buttons: Long,
    val leftX: Int,
    val leftY: Int,
    val rightX: Int,
    val rightY: Int,
    val batteryMillivolts: Int,
)

object JoyCon2Protocol {
    const val NINTENDO_MANUFACTURER_ID = 0x0553

    const val SERVICE_UUID = "ab7de9be-89fe-49ad-828f-118f09df7fd0"
    const val INPUT_UUID = "ab7de9be-89fe-49ad-828f-118f09df7fd2"
    const val WRITE_UUID = "649d4ac9-8eb7-4e6c-af44-1ea54fe5f005"
    const val COMMAND_RESPONSE_UUID = "c765a961-d9d8-4d36-a20a-5315b111836a"
    const val CCCD_UUID = "00002902-0000-1000-8000-00805f9b34fb"

    // Buttons, uint32 little-endian at offset 0x03.
    const val BTN_Y = 0x00000100L
    const val BTN_X = 0x00000200L
    const val BTN_B = 0x00000400L
    const val BTN_A = 0x00000800L
    const val BTN_SR_RIGHT = 0x00001000L
    const val BTN_SL_RIGHT = 0x00002000L
    const val BTN_R = 0x00004000L
    const val BTN_ZR = 0x00008000L
    const val BTN_MINUS = 0x00010000L
    const val BTN_PLUS = 0x00020000L
    const val BTN_RS = 0x00040000L
    const val BTN_LS = 0x00080000L
    const val BTN_HOME = 0x00100000L
    const val BTN_CAPTURE = 0x00200000L
    const val BTN_CHAT = 0x00400000L
    const val BTN_DOWN = 0x01000000L
    const val BTN_UP = 0x02000000L
    const val BTN_RIGHT = 0x04000000L
    const val BTN_LEFT = 0x08000000L
    const val BTN_SR_LEFT = 0x10000000L
    const val BTN_SL_LEFT = 0x20000000L
    const val BTN_L = 0x40000000L
    const val BTN_ZL = 0x80000000L

    const val LEFT_JOYCON_BUTTONS = BTN_ZL or BTN_L or BTN_MINUS or BTN_LS or BTN_DOWN or BTN_UP or
        BTN_RIGHT or BTN_LEFT or BTN_CAPTURE or BTN_SR_LEFT or BTN_SL_LEFT
    const val RIGHT_JOYCON_BUTTONS = BTN_HOME or BTN_CHAT or BTN_PLUS or BTN_SR_RIGHT or BTN_SL_RIGHT or
        BTN_R or BTN_ZR or BTN_RS or BTN_Y or BTN_X or BTN_B or BTN_A

    const val LED_PLAYER_1 = 0x01
    const val LED_ALL_FLASHING = 0xF0

    /** The soft click-click the console plays on connection. */
    const val VIBRATION_CONNECTED = 0x03

    private const val MIN_REPORT_SIZE = 0x3B
    private const val PRODUCT_ID_LOW = 5
    private const val HOST_MAC_OFFSET = 10
    private const val HOST_MAC_LENGTH = 6

    /** Buttons and standard input, then motion and the rest. Sent 500 ms apart after subscribing. */
    val SELECT_FEATURES: ByteArray = command(0x0C, 0x02, 0xFF, 0x00, 0x00, 0x00)
    val ENABLE_FEATURES: ByteArray = command(0x0C, 0x04, 0xFF, 0x00, 0x00, 0x00)

    fun playerLed(mask: Int): ByteArray = command(0x09, 0x07, mask, 0, 0, 0, 0, 0, 0, 0)

    fun vibrationSample(id: Int): ByteArray = command(0x0A, 0x02, id, 0x00, 0x00, 0x00)

    /** The controller echoes a player LED command on the command-response characteristic. */
    fun isLedEcho(reply: ByteArray): Boolean =
        reply.size > 3 && reply[0] == 0x09.toByte() && reply[1] == 0x01.toByte() && reply[3] == 0x07.toByte()

    /** Header: id, request marker, Bluetooth transport, sub-command, unknown, data length, two reserved bytes. */
    private fun command(id: Int, sub: Int, vararg data: Int): ByteArray {
        val header = intArrayOf(id, 0x91, 0x01, sub, 0x00, data.size, 0x00, 0x00)
        return ByteArray(header.size + data.size) { i ->
            (if (i < header.size) header[i] else data[i - header.size]).toByte()
        }
    }

    /** Controller type from the advertisement's manufacturer data (company ID already stripped). */
    fun sideOf(manufacturerData: ByteArray): JoyCon2Side? {
        if (manufacturerData.size <= PRODUCT_ID_LOW) return null
        return when (manufacturerData[PRODUCT_ID_LOW].toInt() and 0xFF) {
            0x67 -> JoyCon2Side.LEFT
            0x66 -> JoyCon2Side.RIGHT
            0x69 -> JoyCon2Side.PRO
            else -> null
        }
    }

    /**
     * True while SYNC is held: the stored-host address in the advertisement is zeroed. A button press on a
     * synced controller advertises with its console's address instead, and only that console can connect.
     */
    fun isPairing(manufacturerData: ByteArray): Boolean {
        if (manufacturerData.size < HOST_MAC_OFFSET + HOST_MAC_LENGTH) return true
        for (i in HOST_MAC_OFFSET until HOST_MAC_OFFSET + HOST_MAC_LENGTH) {
            if (manufacturerData[i] != 0.toByte()) return false
        }
        return true
    }

    fun parse(data: ByteArray, side: JoyCon2Side): JoyCon2Report? {
        if (data.size < MIN_REPORT_SIZE) return null
        val raw = u8(data, 0x03).toLong() or (u8(data, 0x04).toLong() shl 8) or
            (u8(data, 0x05).toLong() shl 16) or (u8(data, 0x06).toLong() shl 24)
        val buttons = when (side) {
            JoyCon2Side.LEFT -> raw and LEFT_JOYCON_BUTTONS
            JoyCon2Side.RIGHT -> raw and RIGHT_JOYCON_BUTTONS
            JoyCon2Side.PRO -> raw
        }
        val left = stick(data, 0x0A)
        val right = stick(data, 0x0D)
        return JoyCon2Report(
            buttons = buttons,
            leftX = left and 0xFFF,
            leftY = (left shr 12) and 0xFFF,
            rightX = right and 0xFFF,
            rightY = (right shr 12) and 0xFFF,
            batteryMillivolts = u8(data, 0x1F) or (u8(data, 0x20) shl 8),
        )
    }

    /** Two 12-bit values packed in 3 bytes. */
    private fun stick(data: ByteArray, offset: Int): Int =
        u8(data, offset) or (u8(data, offset + 1) shl 8) or (u8(data, offset + 2) shl 16)

    private fun u8(data: ByteArray, offset: Int): Int = data[offset].toInt() and 0xFF
}
