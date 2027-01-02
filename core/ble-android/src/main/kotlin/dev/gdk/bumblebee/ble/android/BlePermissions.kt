package dev.gdk.bumblebee.ble.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Android 12+ runtime checks for the "Nearby devices" permissions.
 *
 * Every Bluetooth call we make on the bike link (getRemoteDevice().bondState, connectGatt, bonded
 * devices, device names) throws a SecurityException without BLUETOOTH_CONNECT, and scanning needs
 * BLUETOOTH_SCAN. The grant can be missing even with a saved bike: a reinstall that restores a
 * backup brings the bike MAC back but not the permissions. So check before every such call.
 */
object BlePermissions {

    /** [dev.gdk.bumblebee.ble.ConnectionState.Failed.reason] used when Nearby devices is not allowed. */
    const val MISSING_REASON = "Nearby devices permission needed"

    /** The permissions to ask for before linking to the bike (empty below Android 12). */
    val nearby: Array<String>
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            emptyArray()
        }

    /** True when we may connect to, or read details of, a Bluetooth device. */
    fun canConnect(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            granted(context, Manifest.permission.BLUETOOTH_CONNECT)

    /** True when we may run an LE scan and read what it finds. */
    fun canScan(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            (granted(context, Manifest.permission.BLUETOOTH_SCAN) && canConnect(context))

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
