package dev.gdk.bumblebee.ble.android

import android.Manifest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.gdk.bumblebee.ble.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * A reinstall that restores a backup brings the saved bike back without Nearby devices allowed.
 * Connecting then must report it, not crash the app with a SecurityException.
 */
@RunWith(RobolectricTestRunner::class)
class BlePermissionTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `connect without Nearby devices reports it instead of crashing`() {
        shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        assertFalse(BlePermissions.canConnect(app))
        val client = BleClient(app)
        client.connect("AA:BB:CC:DD:EE:FF")
        val state = client.state.value
        assertTrue(state is ConnectionState.Failed)
        assertEquals(BlePermissions.MISSING_REASON, (state as ConnectionState.Failed).reason)
        client.shutdown()
    }

    @Test
    fun `scan without Nearby devices does not start`() {
        shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        assertFalse(BleScanner(app).start())
    }

    @Test
    fun `granted Nearby devices lets the link try`() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        assertTrue(BlePermissions.canConnect(app))
        assertTrue(BlePermissions.canScan(app))
        shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
    }
}
