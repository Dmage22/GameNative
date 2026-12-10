package app.gamenative.joycon2

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.gamenative.R
import app.gamenative.ui.component.settings.SettingsMenuLink
import app.gamenative.ui.component.settings.SettingsSwitch
import app.gamenative.ui.theme.settingsTileColorsAlt
import app.gamenative.ui.util.SnackbarManager

/** The opt-in switch and what this install has learned, kept apart from GameNative's own preferences. */
object JoyCon2Settings {
    private const val PREFS = "joycon2"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_SCAN_FILTER_WORKS = "scan_filter_works"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    /** True once a filtered scan has found a controller on this device, so the filter can be trusted. */
    fun scanFilterWorks(context: Context): Boolean = prefs(context).getBoolean(KEY_SCAN_FILTER_WORKS, false)

    fun setScanFilterWorks(context: Context) {
        prefs(context).edit().putBoolean(KEY_SCAN_FILTER_WORKS, true).apply()
    }
}

/**
 * What Android wants before it lets the app scan for and connect to a controller.
 *
 * Android 12+ has the Nearby devices permissions. A build that targets Android 11 or lower (the legacy
 * flavor targets 9) only gets scan results with a location permission as well, and with Location on.
 */
object JoyCon2Permissions {
    fun needsLocation(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.applicationInfo.targetSdkVersion < Build.VERSION_CODES.S

    fun required(context: Context): Array<String> {
        val permissions = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions += Manifest.permission.BLUETOOTH_SCAN
            permissions += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (needsLocation(context)) {
            permissions += Manifest.permission.ACCESS_COARSE_LOCATION
            permissions += Manifest.permission.ACCESS_FINE_LOCATION
        }
        return permissions.toTypedArray()
    }

    fun granted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!has(context, Manifest.permission.BLUETOOTH_SCAN)) return false
            if (!has(context, Manifest.permission.BLUETOOTH_CONNECT)) return false
        }
        if (!needsLocation(context)) return true
        if (has(context, Manifest.permission.ACCESS_FINE_LOCATION)) return true
        // Approximate location is enough for a build that targets Android 9 or lower.
        return context.applicationInfo.targetSdkVersion < Build.VERSION_CODES.Q &&
            has(context, Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    fun locationIsOn(context: Context): Boolean {
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            manager.isLocationEnabled
        } else {
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }
    }

    private fun has(context: Context, permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}

/** The Settings rows: the opt-in switch and a way to share the last session's log. */
@Composable
fun JoyCon2SettingsItems() {
    val context = LocalContext.current
    // Shown as on only while the permissions are still held, since the launch path won't start without them.
    var enabled by rememberSaveable {
        mutableStateOf(JoyCon2Settings.isEnabled(context) && JoyCon2Permissions.granted(context))
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        // A dismissed dialog comes back as an empty map, so ask the system what is actually held.
        val granted = JoyCon2Permissions.granted(context)
        JoyCon2Settings.setEnabled(context, granted)
        enabled = granted
        if (!granted) SnackbarManager.show(context.getString(R.string.joycon2_permission_denied))
    }
    SettingsSwitch(
        colors = settingsTileColorsAlt(),
        title = { Text(text = stringResource(R.string.joycon2_title)) },
        subtitle = {
            Text(
                text = stringResource(
                    if (JoyCon2Permissions.needsLocation(context)) {
                        R.string.joycon2_subtitle_location
                    } else {
                        R.string.joycon2_subtitle
                    },
                ),
            )
        },
        state = enabled,
        onCheckedChange = { on ->
            if (!on || JoyCon2Permissions.granted(context)) {
                JoyCon2Settings.setEnabled(context, on)
                enabled = on
            } else {
                permissionLauncher.launch(JoyCon2Permissions.required(context))
            }
        },
    )
    SettingsMenuLink(
        colors = settingsTileColorsAlt(),
        title = { Text(text = stringResource(R.string.joycon2_share_log_title)) },
        subtitle = { Text(text = stringResource(R.string.joycon2_share_log_subtitle)) },
        onClick = {
            val log = JoyCon2Log.text(context)
            if (log.isEmpty()) {
                SnackbarManager.show(context.getString(R.string.joycon2_share_log_empty))
            } else {
                val send = Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "GameNative Joy-Con 2 log")
                    .putExtra(Intent.EXTRA_TEXT, log)
                runCatching {
                    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        },
    )
}
