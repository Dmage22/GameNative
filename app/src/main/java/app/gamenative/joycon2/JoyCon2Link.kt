package app.gamenative.joycon2

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import java.util.ArrayDeque
import java.util.UUID

/**
 * One Bluetooth LE connection to a Switch 2 controller: connect, raise the MTU, subscribe to the input
 * characteristic and send the two commands that start the 63-byte input reports.
 *
 * Every method and every GATT callback runs on [handler]'s thread, so nothing here is locked.
 * The sequence is ported from JoeGeC/joycon2android (GPL-3.0), JoyconConnection and CommonSession.
 */
@SuppressLint("MissingPermission")
internal class JoyCon2Link(
    private val context: Context,
    private val device: BluetoothDevice,
    val side: JoyCon2Side,
    private val handler: Handler,
    private val listener: Listener,
) {
    interface Listener {
        fun onReady(link: JoyCon2Link)
        fun onReport(link: JoyCon2Link, data: ByteArray)
        fun onClosed(link: JoyCon2Link, reason: String, wasReady: Boolean)
    }

    val address: String = device.address

    var ready = false
        private set

    private var gatt: BluetoothGatt? = null
    private var closed = false
    private var writeCharacteristic: BluetoothGattCharacteristic? = null

    private class Op(val gapMs: Long, val run: () -> Boolean)

    // Android drops a GATT operation issued while another is outstanding, so they go one at a time.
    private val ops = ArrayDeque<Op>()
    private var inFlight: Op? = null
    private var awaitingCallback = false
    private val opTimeout = Runnable {
        JoyCon2Log.w("[$side] A Bluetooth operation got no answer; moving on")
        opDone()
    }
    private val advance = Runnable {
        inFlight = null
        pump()
    }

    private var ledMask = JoyCon2Protocol.LED_ALL_FLASHING
    private var ledAttemptsLeft = 0
    private val ledRetry = Runnable { sendLed() }

    private val setupTimeout = Runnable { fail("no connection within ${SETUP_TIMEOUT_MS / 1000} s") }

    private var reportCount = 0
    private var reportWindowStart = 0L

    fun connect() {
        JoyCon2Log.i("[$side] Connecting to $address")
        gatt = runCatching {
            device.connectGatt(
                context, false, callback, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler,
            )
        }.onFailure { JoyCon2Log.w("[$side] connectGatt threw $it") }.getOrNull()
        if (gatt == null) {
            fail("could not start a connection")
            return
        }
        handler.postDelayed(setupTimeout, SETUP_TIMEOUT_MS)
    }

    /** Lights the player LEDs, resending until the controller echoes the command: a write can be lost. */
    fun setPlayerLed(mask: Int) {
        ledMask = mask
        ledAttemptsLeft = LED_ATTEMPTS
        sendLed()
    }

    fun vibrate(sample: Int) {
        if (!ready) return
        enqueue { write(JoyCon2Protocol.vibrationSample(sample)) }
    }

    fun close() {
        if (closed) return
        closed = true
        ready = false
        handler.removeCallbacks(setupTimeout)
        handler.removeCallbacks(opTimeout)
        handler.removeCallbacks(advance)
        handler.removeCallbacks(ledRetry)
        ops.clear()
        inFlight = null
        val g = gatt
        gatt = null
        runCatching {
            g?.disconnect()
            g?.close()
        }
    }

    private fun fail(reason: String) {
        if (closed) return
        val wasReady = ready
        JoyCon2Log.w("[$side] Closed: $reason")
        close()
        listener.onClosed(this, reason, wasReady)
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (closed) return
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                JoyCon2Log.i("[$side] Connected; asking for MTU $DESIRED_MTU")
                if (!g.requestMtu(DESIRED_MTU)) fail("the MTU request was refused")
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                fail("disconnected (status $status)")
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (closed) return
            JoyCon2Log.i("[$side] MTU $mtu (status $status)")
            if (mtu < MIN_MTU) JoyCon2Log.w("[$side] MTU $mtu is too small for the 63-byte reports")
            if (!g.discoverServices()) fail("service discovery was refused")
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (closed) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail("service discovery failed (status $status)")
                return
            }
            startSession(g)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) JoyCon2Log.w("[$side] Subscribe failed (status $status)")
            opDone()
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            opDone()
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            onNotification(characteristic.uuid, value)
        }

        @Deprecated("Deprecated in API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                onNotification(characteristic.uuid, characteristic.value ?: return)
            }
        }
    }

    private fun startSession(g: BluetoothGatt) {
        val service = g.getService(SERVICE)
        if (service == null) {
            fail("not a Switch 2 controller (input service missing)")
            return
        }
        val command = service.getCharacteristic(WRITE)
        val input = service.getCharacteristic(INPUT)
        if (command == null || input == null) {
            fail("the controller lacks the input or command characteristic")
            return
        }
        writeCharacteristic = command
        service.getCharacteristic(COMMAND_RESPONSE)?.let { subscribe(g, it) }
        if (!subscribe(g, input)) {
            fail("the input characteristic cannot notify")
            return
        }
        // The controller misses a command sent too soon after the one before.
        enqueue(INIT_GAP_MS) { write(JoyCon2Protocol.SELECT_FEATURES) }
        enqueue(INIT_GAP_MS) { write(JoyCon2Protocol.ENABLE_FEATURES) }
        enqueue {
            handler.removeCallbacks(setupTimeout)
            ready = true
            // The connection interval is the report rate: balanced settles near 30 ms, high near 15 ms.
            val accepted = g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
            JoyCon2Log.i("[$side] Ready (high priority accepted=$accepted)")
            listener.onReady(this)
            false
        }
    }

    /** setCharacteristicNotification alone delivers nothing: the CCCD has to be written too. */
    private fun subscribe(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic): Boolean {
        val cccd = characteristic.getDescriptor(CCCD) ?: return false
        g.setCharacteristicNotification(characteristic, true)
        enqueue { writeDescriptor(g, cccd) }
        return true
    }

    private fun onNotification(uuid: UUID, value: ByteArray) {
        if (closed) return
        when (uuid) {
            INPUT -> {
                countReport(value)
                listener.onReport(this, value)
            }
            COMMAND_RESPONSE -> if (JoyCon2Protocol.isLedEcho(value)) {
                ledAttemptsLeft = 0
                handler.removeCallbacks(ledRetry)
            }
        }
    }

    private fun countReport(value: ByteArray) {
        val now = SystemClock.elapsedRealtime()
        if (reportWindowStart == 0L) {
            reportWindowStart = now
            JoyCon2Log.i("[$side] First report, ${value.size} bytes: ${hex(value)}")
        }
        reportCount++
        if (now - reportWindowStart >= RATE_LOG_MS) {
            JoyCon2Log.i("[$side] $reportCount reports in ${now - reportWindowStart} ms")
            reportCount = 0
            reportWindowStart = now
        }
    }

    private fun sendLed() {
        handler.removeCallbacks(ledRetry)
        if (closed || !ready || ledAttemptsLeft <= 0) return
        ledAttemptsLeft--
        val mask = ledMask
        enqueue { write(JoyCon2Protocol.playerLed(mask)) }
        handler.postDelayed(ledRetry, LED_ECHO_TIMEOUT_MS)
    }

    private fun enqueue(gapMs: Long = 0L, run: () -> Boolean) {
        if (closed) return
        ops.add(Op(gapMs, run))
        pump()
    }

    private fun pump() {
        if (closed || inFlight != null) return
        val op = ops.poll() ?: return
        inFlight = op
        awaitingCallback = true
        if (op.run()) {
            handler.postDelayed(opTimeout, OP_TIMEOUT_MS)
        } else {
            opDone()
        }
    }

    /** The in-flight operation was answered, timed out, or had nothing to wait for. */
    private fun opDone() {
        if (closed || !awaitingCallback) return
        awaitingCallback = false
        handler.removeCallbacks(opTimeout)
        val gapMs = inFlight?.gapMs ?: 0L
        if (gapMs > 0L) handler.postDelayed(advance, gapMs) else advance.run()
    }

    @Suppress("DEPRECATION")
    private fun write(value: ByteArray): Boolean {
        val g = gatt ?: return false
        val characteristic = writeCharacteristic ?: return false
        val type = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return g.writeCharacteristic(characteristic, value, type) == BluetoothStatusCodes.SUCCESS
        }
        characteristic.writeType = type
        characteristic.value = value
        return g.writeCharacteristic(characteristic)
    }

    @Suppress("DEPRECATION")
    private fun writeDescriptor(g: BluetoothGatt, cccd: BluetoothGattDescriptor): Boolean {
        val value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return g.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
        }
        cccd.value = value
        return g.writeDescriptor(cccd)
    }

    private fun hex(value: ByteArray): String = value.joinToString(" ") { "%02X".format(it) }

    private companion object {
        val SERVICE: UUID = UUID.fromString(JoyCon2Protocol.SERVICE_UUID)
        val INPUT: UUID = UUID.fromString(JoyCon2Protocol.INPUT_UUID)
        val WRITE: UUID = UUID.fromString(JoyCon2Protocol.WRITE_UUID)
        val COMMAND_RESPONSE: UUID = UUID.fromString(JoyCon2Protocol.COMMAND_RESPONSE_UUID)
        val CCCD: UUID = UUID.fromString(JoyCon2Protocol.CCCD_UUID)

        // The default MTU of 23 truncates the 63-byte reports.
        const val DESIRED_MTU = 247
        const val MIN_MTU = 66

        const val SETUP_TIMEOUT_MS = 15_000L
        const val OP_TIMEOUT_MS = 2_000L
        const val INIT_GAP_MS = 500L

        // The echo takes about 50 ms.
        const val LED_ECHO_TIMEOUT_MS = 300L
        const val LED_ATTEMPTS = 5

        const val RATE_LOG_MS = 30_000L
    }
}
