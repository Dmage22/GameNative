package app.gamenative.joycon2

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import app.gamenative.R
import app.gamenative.ui.util.SnackbarManager
import com.winlator.inputcontrols.ControllerManager
import com.winlator.xserver.XServer

/**
 * Nintendo Switch 2 controllers as a gamepad inside a running game, with no helper app.
 *
 * Android can't pair these controllers from its Bluetooth settings: they speak Nintendo's own protocol over
 * Bluetooth LE. So while a game runs this scans for a controller with SYNC held, connects to it directly and
 * writes its input into the game's virtual XInput pad, the way the Steam Controller driver does. A left and a
 * right Joy-Con 2 are two Bluetooth devices and become one gamepad.
 *
 * SYNC has to be held each session: a button press only wakes a controller towards the console it is synced
 * to, and Android cannot connect as that console.
 *
 * [start] and [stop] are the only entry points, called from the game screen.
 */
object JoyCon2Session {
    private var thread: HandlerThread? = null
    private var active: Run? = null

    // The game screen is torn down and rebuilt whenever its activity is recreated mid-game. A stop is therefore
    // held back briefly, and a start that follows within that time keeps the controllers connected.
    private const val STOP_GRACE_MS = 3_000L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val delayedStop = Runnable { stopNow() }

    @JvmStatic
    @Synchronized
    fun start(context: Context, xServer: XServer?) {
        mainHandler.removeCallbacks(delayedStop)
        val app = context.applicationContext
        if (xServer == null || !JoyCon2Settings.isEnabled(app)) {
            stopNow()
            return
        }
        if (!JoyCon2Permissions.granted(app)) {
            JoyCon2Log.w("Enabled, but the Bluetooth permissions are no longer granted")
            stopNow()
            return
        }
        val current = active
        if (current != null) {
            current.handler.post { current.attach(xServer) }
            return
        }
        val newThread = HandlerThread("JoyCon2").also { it.start() }
        val run = Run(app, xServer, Handler(newThread.looper))
        thread = newThread
        active = run
        run.handler.post { run.begin() }
    }

    @JvmStatic
    @Synchronized
    fun stop() {
        if (active == null) return
        mainHandler.removeCallbacks(delayedStop)
        mainHandler.postDelayed(delayedStop, STOP_GRACE_MS)
    }

    @Synchronized
    private fun stopNow() {
        mainHandler.removeCallbacks(delayedStop)
        val run = active ?: return
        val oldThread = thread
        active = null
        thread = null
        run.handler.post {
            run.end()
            oldThread?.quitSafely()
        }
    }

    /** One game session. Everything below [begin] runs on [handler]'s thread. */
    @SuppressLint("MissingPermission")
    private class Run(
        private val context: Context,
        private var xServer: XServer,
        val handler: Handler,
    ) : JoyCon2Link.Listener {
        private val uiHandler = Handler(Looper.getMainLooper())
        private val adapter: BluetoothAdapter? =
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

        private val links = HashMap<String, JoyCon2Link>()
        private val retryNotBefore = HashMap<String, Long>()
        private val loggedAddresses = HashSet<String>()
        private val pad = JoyCon2Pad()

        private var ended = false
        private var reservedSlot = -1
        private var gamepadSlot = 0

        private var scanning = false
        private var lastScanStart = 0L

        // A manufacturer filter keeps other devices' advertisements out of the app, but some phones match
        // nothing with one. So the first sessions scan unfiltered, as joycon2android does, while a second,
        // filtered scan checks whether the filter sees the controller too. Once it has, later sessions use it.
        private var useScanFilter = JoyCon2Settings.scanFilterWorks(context)
        private var probing = false
        private var probeDone = false
        private val scanTick = Runnable { startScan(lowLatency = false) }

        fun begin() {
            JoyCon2Log.i(
                "Session start: Android ${Build.VERSION.SDK_INT}, target ${context.applicationInfo.targetSdkVersion}, " +
                    "${Build.MANUFACTURER} ${Build.MODEL}",
            )
            if (JoyCon2Permissions.needsLocation(context) && !JoyCon2Permissions.locationIsOn(context)) {
                JoyCon2Log.w("Location is off, so Android will hide scan results from this build")
                notice(context.getString(R.string.joycon2_location_off))
            }
            startScan(lowLatency = true)
        }

        /** The game view was rebuilt around the same session: write to its X server from now on. */
        fun attach(newXServer: XServer) {
            if (ended || newXServer === xServer) return
            xServer = newXServer
            JoyCon2Log.i("Game view rebuilt; controllers kept")
            push()
        }

        fun end() {
            if (ended) return
            ended = true
            handler.removeCallbacks(scanTick)
            stopScan()
            links.values.forEach { it.close() }
            links.clear()
            pad.release(JoyCon2Side.PRO)
            push()
            releaseSlot()
            JoyCon2Log.i("Session end")
            JoyCon2Log.save(context)
        }

        // ---- Scanning ----

        /** A Pro Controller, or a left and a right Joy-Con, is a full gamepad. */
        private fun wantsMore(): Boolean {
            var left = false
            var right = false
            for (link in links.values) {
                when (link.side) {
                    JoyCon2Side.PRO -> return false
                    JoyCon2Side.LEFT -> left = true
                    JoyCon2Side.RIGHT -> right = true
                }
            }
            return !(left && right)
        }

        private fun startScan(lowLatency: Boolean) {
            handler.removeCallbacks(scanTick)
            stopScan()
            if (ended || !wantsMore()) return

            // Android quietly blocks an app that starts scans too often.
            val now = SystemClock.elapsedRealtime()
            val wait = lastScanStart + MIN_SCAN_GAP_MS - now
            if (lastScanStart != 0L && wait > 0L) {
                handler.postDelayed(scanTick, wait)
                return
            }
            val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
            if (scanner == null) {
                JoyCon2Log.w("Bluetooth is off; trying again shortly")
                handler.postDelayed(scanTick, BLUETOOTH_OFF_RETRY_MS)
                return
            }
            val settings = ScanSettings.Builder()
                .setScanMode(if (lowLatency) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_BALANCED)
                .build()
            val started = runCatching {
                scanner.startScan(if (useScanFilter) nintendoFilter() else null, settings, scanCallback)
            }.onFailure { JoyCon2Log.w("Scan could not start: $it") }.isSuccess
            lastScanStart = now
            if (!started) {
                handler.postDelayed(scanTick, BLUETOOTH_OFF_RETRY_MS)
                return
            }
            scanning = true
            JoyCon2Log.i("Scanning (${if (lowLatency) "fast" else "balanced"}, filter=$useScanFilter)")
            if (!useScanFilter && !probeDone) {
                probeDone = true
                probing = runCatching { scanner.startScan(nintendoFilter(), settings, probeCallback) }.isSuccess
            }
            // The fast scan gives way to a lighter one, which restarts before Android downgrades it.
            handler.postDelayed(scanTick, if (lowLatency) FAST_SCAN_MS else RESCAN_MS)
        }

        private fun nintendoFilter(): List<ScanFilter> = listOf(
            ScanFilter.Builder()
                .setManufacturerData(JoyCon2Protocol.NINTENDO_MANUFACTURER_ID, ByteArray(0))
                .build(),
        )

        private fun stopScan() {
            if (probing) {
                probing = false
                runCatching { adapter?.bluetoothLeScanner?.stopScan(probeCallback) }
            }
            if (!scanning) return
            scanning = false
            runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        }

        private val probeCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                result.scanRecord?.getManufacturerSpecificData(JoyCon2Protocol.NINTENDO_MANUFACTURER_ID) ?: return
                handler.post {
                    if (ended || JoyCon2Settings.scanFilterWorks(context)) return@post
                    JoyCon2Settings.setScanFilterWorks(context)
                    JoyCon2Log.i("The scan filter works on this device; later sessions will use it")
                }
            }
        }

        // Results arrive on the main thread; unfiltered scans see every device nearby, so drop the rest here.
        private val scanCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val data = result.scanRecord
                    ?.getManufacturerSpecificData(JoyCon2Protocol.NINTENDO_MANUFACTURER_ID) ?: return
                handler.post { onFound(result, data) }
            }

            override fun onScanFailed(errorCode: Int) {
                handler.post {
                    JoyCon2Log.w("Scan failed (error $errorCode)")
                    scanning = false
                    if (!ended) {
                        handler.removeCallbacks(scanTick)
                        handler.postDelayed(scanTick, BLUETOOTH_OFF_RETRY_MS)
                    }
                }
            }
        }

        private fun onFound(result: ScanResult, data: ByteArray) {
            if (ended) return
            val address = result.device.address
            val firstSighting = loggedAddresses.add(address)
            if (firstSighting) {
                JoyCon2Log.i("Saw $address rssi=${result.rssi} data=${data.joinToString(" ") { "%02X".format(it) }}")
            }
            if (!JoyCon2Protocol.isPairing(data)) {
                if (firstSighting) JoyCon2Log.i("$address is not in SYNC mode; hold its SYNC button")
                return
            }
            if (links.containsKey(address)) return
            val notBefore = retryNotBefore[address]
            if (notBefore != null && SystemClock.elapsedRealtime() < notBefore) return
            val side = JoyCon2Protocol.sideOf(data)
            if (side == null) {
                if (firstSighting) JoyCon2Log.i("$address is not a Joy-Con 2 or Switch 2 Pro Controller")
                return
            }
            // One gamepad: a second controller of a side already held, or a mix with a Pro, is left alone.
            if (links.values.any { it.side == side || it.side == JoyCon2Side.PRO }) return
            if (side == JoyCon2Side.PRO && links.isNotEmpty()) return

            val link = JoyCon2Link(context, result.device, side, handler, this)
            links[address] = link
            link.connect()
        }

        // ---- Links ----

        override fun onReady(link: JoyCon2Link) {
            if (ended) return
            reserveSlot()
            link.setPlayerLed(JoyCon2Protocol.LED_PLAYER_1)
            link.vibrate(JoyCon2Protocol.VIBRATION_CONNECTED)
            notice(context.getString(R.string.joycon2_connected, name(link.side)))
            if (!wantsMore()) {
                handler.removeCallbacks(scanTick)
                stopScan()
                JoyCon2Log.i("Gamepad complete; scan stopped")
            }
        }

        override fun onReport(link: JoyCon2Link, data: ByteArray) {
            if (ended || !link.ready) return
            val report = JoyCon2Protocol.parse(data, link.side) ?: return
            pad.onReport(link.side, report)
            push()
        }

        override fun onClosed(link: JoyCon2Link, reason: String, wasReady: Boolean) {
            if (ended) return
            links.remove(link.address)
            // Rapid repeated connects make the controller stop answering.
            retryNotBefore[link.address] = SystemClock.elapsedRealtime() + RECONNECT_COOLDOWN_MS
            pad.release(link.side)
            push()
            if (links.isEmpty()) releaseSlot()
            if (wasReady) notice(context.getString(R.string.joycon2_disconnected, name(link.side)))
            if (!scanning) startScan(lowLatency = false)
        }

        // ---- Output ----

        private fun push() {
            val winHandler = xServer.winHandler ?: return
            winHandler.sendVirtualGamepadState(pad.state, gamepadSlot)
            // Player 1's state is also read from the current controller, as the Steam Controller driver does.
            if (gamepadSlot == 0 && reservedSlot == 0) winHandler.currentController?.state?.copy(pad.state)
        }

        /**
         * These controllers are not Android input devices, so the slot assigner can't see them. Without the
         * reservation it would hand the same slot to the next physical pad.
         */
        private fun reserveSlot() {
            if (reservedSlot < 0) {
                reservedSlot = runCatching { ControllerManager.getInstance().reserveVirtualSlot() }.getOrDefault(-1)
                JoyCon2Log.i("Gamepad slot ${if (reservedSlot >= 0) reservedSlot + 1 else 1} (reserved=${reservedSlot >= 0})")
            }
            gamepadSlot = if (reservedSlot >= 0) reservedSlot else 0
        }

        private fun releaseSlot() {
            if (reservedSlot >= 0) {
                runCatching { ControllerManager.getInstance().releaseVirtualSlot(reservedSlot) }
                reservedSlot = -1
            }
            gamepadSlot = 0
        }

        private fun name(side: JoyCon2Side): String = context.getString(
            when (side) {
                JoyCon2Side.LEFT -> R.string.joycon2_name_left
                JoyCon2Side.RIGHT -> R.string.joycon2_name_right
                JoyCon2Side.PRO -> R.string.joycon2_name_pro
            },
        )

        private fun notice(message: String) {
            JoyCon2Log.i("Notice: $message")
            uiHandler.post { runCatching { SnackbarManager.show(message) } }
        }

        private companion object {
            // Long enough to hold SYNC on both halves after the game starts.
            const val FAST_SCAN_MS = 30_000L

            // Android downgrades a scan that runs for 30 minutes, after which it reports nothing.
            const val RESCAN_MS = 10 * 60_000L

            // Android allows five scan starts in 30 seconds.
            const val MIN_SCAN_GAP_MS = 10_000L
            const val BLUETOOTH_OFF_RETRY_MS = 10_000L
            const val RECONNECT_COOLDOWN_MS = 3_000L
        }
    }
}
