package app.gamenative.joycon2

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * Keeps the last lines the Joy-Con 2 code logged, so a session can be shared from Settings without adb.
 * The buffer is also written to a file, so it survives the game closing the app.
 */
object JoyCon2Log {
    private const val TAG = "JoyCon2"
    private const val MAX_LINES = 600
    private const val FILE_NAME = "joycon2-last.log"

    private val lines = ArrayDeque<String>()
    private val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun i(message: String) {
        Log.i(TAG, message)
        add(message)
    }

    fun w(message: String) {
        Log.w(TAG, message)
        add("WARN $message")
    }

    @Synchronized
    private fun add(message: String) {
        if (lines.size >= MAX_LINES) lines.removeFirst()
        lines.addLast("${clock.format(Date())} $message")
    }

    @Synchronized
    private fun snapshot(): String = lines.joinToString("\n")

    fun save(context: Context) {
        val text = snapshot()
        if (text.isEmpty()) return
        runCatching { File(context.cacheDir, FILE_NAME).writeText(text) }
    }

    /** This run's lines, or the last saved session's when nothing was logged since the app started. */
    fun text(context: Context): String {
        val current = snapshot()
        if (current.isNotEmpty()) return current
        return runCatching { File(context.cacheDir, FILE_NAME).readText() }.getOrDefault("")
    }
}
