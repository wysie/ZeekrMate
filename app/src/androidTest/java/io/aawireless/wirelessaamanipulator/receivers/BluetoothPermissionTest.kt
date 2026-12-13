package io.aawireless.wirelessaamanipulator.receivers

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class BluetoothPermissionTest {
    @Test fun disablingEnhancementStopsOnlyTheBridgeAndInvalidatesLateConnections() {
        val addresses = BluetoothReceiver::class.java.getDeclaredField("ACL_CONNECTED_ADDRS").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val live = addresses.get(null) as MutableSet<String>
        var stops = 0
        val disabled = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().context) {
            override fun checkSelfPermission(permission: String) = PackageManager.PERMISSION_GRANTED
            override fun stopService(service: Intent): Boolean {
                assertEquals(io.aawireless.wirelessaamanipulator.services.MainTaskService::class.java.name, service.component?.className)
                stops++
                return true
            }
        }
        val address = "02:00:00:00:00:01"
        live.add(address)
        BluetoothReceiver.stopEnhancement(disabled)
        assertFalse(BluetoothReceiver.isAclConnected(address))
        assertEquals(1, stops)
        live.add(address)
        BluetoothReceiver().onSupportedDevice(disabled, Intent(BluetoothDevice.ACTION_ACL_DISCONNECTED))
        assertFalse(BluetoothReceiver.isAclConnected(address))
        assertEquals(2, stops)
    }

    @Test fun deniedBluetoothPermissionClearsLiveConnectionBeforeAccessingDeviceOrSettings() {
        val addresses = BluetoothReceiver::class.java.getDeclaredField("ACL_CONNECTED_ADDRS").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val live = addresses.get(null) as MutableSet<String>
        val address = "02:00:00:00:00:01"
        val denied = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().context) {
            override fun checkSelfPermission(permission: String): Int {
                assertEquals(Manifest.permission.BLUETOOTH_CONNECT, permission)
                return PackageManager.PERMISSION_DENIED
            }
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = error("Reached protected workflow")
        }
        live.add(address)
        try {
            BluetoothReceiver().onSupportedDevice(denied, Intent(BluetoothDevice.ACTION_ACL_CONNECTED))
            assertFalse(live.contains(address))
        } finally { live.remove(address) }
    }
}
