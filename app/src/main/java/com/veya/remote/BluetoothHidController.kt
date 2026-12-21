package com.veya.remote

import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executor

/**
 * Turns the Android phone into a standard Bluetooth HID keyboard/consumer
 * control. The target TV pairs with the phone from its own Bluetooth settings.
 */
class BluetoothHidController(
    private val context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onStatus(message: String)
        fun onConnectionChanged(connected: Boolean, hostName: String)
        fun onRegistered(registered: Boolean)
    }

    companion object {
        const val REQUEST_DISCOVERABLE = 301
        private const val PREFS = "veya_hid_pairing"
        private const val PREF_HOST_ADDRESS = "host_address"
        private const val PREF_HOST_NAME = "host_name"

        // Report 1: standard 8-byte keyboard report.
        // Report 2: 16-bit Consumer Control usage (volume, power, home, etc.).
        private val REPORT_DESCRIPTOR = hexBytes(
            "05 01 09 06 A1 01 " +
            "85 01 " +
            "05 07 19 E0 29 E7 15 00 25 01 75 01 95 08 81 02 " +
            "95 01 75 08 81 01 " +
            "95 06 75 08 15 00 25 65 05 07 19 00 29 65 81 00 " +
            "C0 " +
            "05 0C 09 01 A1 01 " +
            "85 02 " +
            "15 00 26 FF 03 19 00 2A FF 03 75 10 95 01 81 00 " +
            "C0"
        )

        private fun hexBytes(value: String): ByteArray =
            value.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()
    }

    private val adapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executor { command -> handler.post(command) }

    @Volatile private var hid: BluetoothHidDevice? = null
    @Volatile private var registered = false
    @Volatile private var connectedHost: BluetoothDevice? = null
    private var profileRequested = false
    @Volatile private var bondReceiverRegistered = false

    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(receiverContext: Context?, intent: Intent?) {
            if (intent?.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return

            val device = (try {
                if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                }
            } catch (_: Exception) {
                null
            }) ?: return

            when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)) {
                BluetoothDevice.BOND_BONDING -> {
                    listener.onStatus("Pairing with " + safeName(device) + "… keep Veya Remote open.")
                }
                BluetoothDevice.BOND_BONDED -> {
                    val name = safeName(device)
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putString(PREF_HOST_ADDRESS, device.address)
                        .putString(PREF_HOST_NAME, name)
                        .apply()
                    listener.onStatus("Paired with $name. Requesting Bluetooth HID connection…")
                    handler.postDelayed({ connectPairedHost(device) }, 900)
                }
                BluetoothDevice.BOND_NONE -> {
                    if (connectedHost?.address == device.address) {
                        connectedHost = null
                        listener.onConnectionChanged(false, safeName(device))
                    }
                }
            }
        }
    }

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registeredNow: Boolean) {
            registered = registeredNow
            listener.onRegistered(registeredNow)
            if (registeredNow) {
                if (pluggedDevice != null) {
                    markConnected(pluggedDevice)
                } else {
                    listener.onStatus("Bluetooth HID ready. On the TV, add this phone as a Bluetooth keyboard.")
                    reconnectSavedHost()
                }
            } else {
                connectedHost = null
                listener.onConnectionChanged(false, "")
                listener.onStatus("Bluetooth HID registration stopped. Keep Veya Remote open and tap Make discoverable again.")
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> markConnected(device)
                BluetoothProfile.STATE_DISCONNECTED -> {
                    if (connectedHost?.address == device.address) connectedHost = null
                    listener.onConnectionChanged(false, safeName(device))
                    listener.onStatus("TV is paired but not connected. Tap Reconnect, or select the phone again in TV Bluetooth settings.")
                }
                BluetoothProfile.STATE_CONNECTING ->
                    listener.onStatus("Connecting to " + safeName(device) + "…")
                BluetoothProfile.STATE_DISCONNECTING ->
                    listener.onStatus("Disconnecting from " + safeName(device) + "…")
            }
        }
    }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
            if (profile != BluetoothProfile.HID_DEVICE) return
            val device = proxy as? BluetoothHidDevice
            if (device == null) {
                listener.onStatus("Android Bluetooth HID service is unavailable on this phone.")
                return
            }
            hid = device
            registerHidApp()
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.HID_DEVICE) {
                hid = null
                registered = false
                connectedHost = null
                listener.onRegistered(false)
                listener.onConnectionChanged(false, "")
                listener.onStatus("Bluetooth HID service stopped. Reopen Veya Remote.")
            }
        }
    }

    fun start() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            listener.onStatus("Bluetooth HID requires Android 9 or newer on the phone.")
            return
        }
        if (adapter == null) {
            listener.onStatus("This phone does not have Bluetooth hardware.")
            return
        }
        if (!adapter.isEnabled) {
            listener.onStatus("Turn on Bluetooth, then tap Start HID again.")
            return
        }
        registerBondReceiver()
        if (profileRequested) return
        profileRequested = true
        listener.onStatus("Starting Bluetooth HID profile…")
        try {
            val accepted = adapter.getProfileProxy(context, profileListener, BluetoothProfile.HID_DEVICE)
            if (!accepted) {
                profileRequested = false
                listener.onStatus("This phone's Bluetooth system did not provide HID Device support.")
            }
        } catch (e: SecurityException) {
            profileRequested = false
            listener.onStatus("Allow Nearby devices permission, then retry.")
        } catch (e: Exception) {
            profileRequested = false
            listener.onStatus("Could not start HID profile: " + (e.message ?: "Bluetooth error"))
        }
    }

    private fun registerBondReceiver() {
        if (bondReceiverRegistered) return
        try {
            val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(bondReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(bondReceiver, filter)
            }
            bondReceiverRegistered = true
        } catch (e: Exception) {
            listener.onStatus("Could not monitor Bluetooth pairing state: " + (e.message ?: "receiver error"))
        }
    }

    private fun markConnected(device: BluetoothDevice) {
        connectedHost = device
        val name = safeName(device)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(PREF_HOST_ADDRESS, device.address)
            .putString(PREF_HOST_NAME, name)
            .apply()
        listener.onConnectionChanged(true, name)
        listener.onStatus("Connected to $name. Bluetooth keyboard and remote are ready.")
    }

    private fun hasSavedHost(): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return !prefs.getString(PREF_HOST_ADDRESS, null).isNullOrBlank()
    }

    private fun connectPairedHost(device: BluetoothDevice) {
        val profile = hid
        if (profile == null || !registered) {
            listener.onStatus("Phone is paired with " + safeName(device) + ", but HID is not registered. Reopen Veya Remote and tap Make discoverable.")
            return
        }
        try {
            val state = profile.getConnectionState(device)
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> markConnected(device)
                BluetoothProfile.STATE_CONNECTING -> listener.onStatus("HID connection to " + safeName(device) + " is already in progress…")
                else -> {
                    listener.onStatus("TV paired. Requesting HID input connection to " + safeName(device) + "…")
                    val accepted = profile.connect(device)
                    if (!accepted) {
                        listener.onStatus("TV pairing is saved, but Android did not accept the HID connect request. On the TV, remove POCO M3 from paired devices, then pair again while Veya Remote is open.")
                    } else {
                        handler.postDelayed({
                            val current = hid ?: return@postDelayed
                            try {
                                when (current.getConnectionState(device)) {
                                    BluetoothProfile.STATE_CONNECTED -> markConnected(device)
                                    BluetoothProfile.STATE_CONNECTING -> listener.onStatus("Connecting to " + safeName(device) + "…")
                                    else -> listener.onStatus("TV is paired, but HID connection has not completed. On the TV, select POCO M3 in Remotes & Accessories and choose Connect if shown.")
                                }
                            } catch (_: Exception) {
                                listener.onStatus("Waiting for the TV to accept the Bluetooth HID connection…")
                            }
                        }, 2500)
                    }
                }
            }
        } catch (e: SecurityException) {
            listener.onStatus("Bluetooth permission denied. Allow Nearby devices and retry.")
        } catch (e: Exception) {
            listener.onStatus("HID connection request failed: " + (e.message ?: "Bluetooth error"))
        }
    }

    private fun registerHidApp() {
        val profile = hid ?: return
        try {
            val settings = BluetoothHidDeviceAppSdpSettings(
                "Veya Remote",
                "Veya Bluetooth TV Remote and Keyboard",
                "Veya",
                BluetoothHidDevice.SUBCLASS1_KEYBOARD,
                REPORT_DESCRIPTOR
            )
            val accepted = profile.registerApp(settings, null, null, executor, callback)
            if (!accepted) listener.onStatus("Android rejected HID registration. Keep the app open and try Start HID again.")
        } catch (e: SecurityException) {
            listener.onStatus("Bluetooth permission is missing. Allow Nearby devices in phone settings.")
        } catch (e: Exception) {
            listener.onStatus("HID registration failed: " + (e.message ?: "Bluetooth error"))
        }
    }

    fun makeDiscoverable(activity: Activity) {
        if (!registered) {
            listener.onStatus("Bluetooth HID is still starting. Wait until HID ready appears, then tap Make discoverable.")
            return
        }
        if (!hasAdvertisePermission()) {
            listener.onStatus("Allow Nearby devices / Bluetooth advertising permission first.")
            return
        }
        try {
            val intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
            }
            activity.startActivityForResult(intent, REQUEST_DISCOVERABLE)
        } catch (e: Exception) {
            listener.onStatus("Phone could not become discoverable: " + (e.message ?: "not supported"))
        }
    }

    fun diagnoseBluetooth(): String {
        val a = adapter ?: return "Bluetooth adapter: NOT AVAILABLE"
        val enabled = try { a.isEnabled } catch (_: Exception) { false }
        val deviceName = try { a.name ?: "(phone name hidden)" } catch (_: Exception) { "(permission denied)" }
        val bonded = try {
            a.bondedDevices.map { device ->
                safeName(device) + " [" + device.address + "] bond=" + device.bondState
            }
        } catch (e: Exception) {
            listOf("Cannot read paired devices: " + (e.message ?: "permission error"))
        }

        val profile = hid
        val proxyStatus = if (profile == null) "NOT CONNECTED" else "AVAILABLE"
        val registrationStatus = if (registered) "REGISTERED" else "NOT REGISTERED"
        val hidConnected = try {
            profile?.connectedDevices?.map { safeName(it) + " [" + it.address + "]" } ?: emptyList()
        } catch (e: Exception) {
            listOf("Cannot read HID connections: " + (e.message ?: "error"))
        }

        val states = if (profile == null) {
            "HID connection states: unavailable (HID profile proxy not connected)"
        } else {
            try {
                bonded.map { entry ->
                    val address = Regex("\\[([0-9A-Fa-f:]{17})\\]").find(entry)?.groupValues?.get(1)
                    val state = address?.let { addr -> profile.getConnectionState(a.getRemoteDevice(addr)) }
                    "$entry HID-state=$state"
                }.joinToString("\\n")
            } catch (e: Exception) {
                "HID connection states unavailable: " + (e.message ?: "error")
            }
        }

        return buildString {
            append("Phone Bluetooth: ").append(if (enabled) "ON" else "OFF")
            append("\\nPhone name: ").append(deviceName)
            append("\\nHID profile proxy: ").append(proxyStatus)
            append("\\nHID app: ").append(registrationStatus)
            append("\\nHID connected devices: ")
            append(if (hidConnected.isEmpty()) "NONE" else hidConnected.joinToString())
            append("\\nPaired devices: ")
            append(if (bonded.isEmpty()) "NONE" else bonded.joinToString(" | "))
            append("\\n").append(states)
        }
    }

    fun reconnectSavedHost() {
        if (hid == null || !registered) {
            listener.onStatus("HID is not registered yet. Keep Veya Remote open and wait for HID ready.")
            return
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val savedAddress = prefs.getString(PREF_HOST_ADDRESS, null)
        try {
            val device = if (!savedAddress.isNullOrBlank()) {
                adapter?.getRemoteDevice(savedAddress)
            } else {
                findAlreadyPairedMiTv()
            }
            if (device == null) {
                listener.onStatus("No paired Mi TV found. On the TV, remove the phone from paired devices, then pair again while Veya Remote is open.")
                return
            }
            prefs.edit()
                .putString(PREF_HOST_ADDRESS, device.address)
                .putString(PREF_HOST_NAME, safeName(device))
                .apply()
            connectPairedHost(device)
        } catch (e: Exception) {
            listener.onStatus("Reconnect failed: " + (e.message ?: "Bluetooth error"))
        }
    }

    private fun findAlreadyPairedMiTv(): BluetoothDevice? {
        val paired = try { adapter?.bondedDevices ?: emptySet() } catch (_: Exception) { emptySet() }
        val candidates = paired.filter { device ->
            val name = safeName(device).uppercase()
            name.contains("MITV") || name.contains("MI TV") ||
                name.contains("XIAOMI") || name.contains("AXS00") ||
                name.contains("AXSO0")
        }
        return candidates.singleOrNull()
    }

    fun forgetSavedHost() {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val address = prefs.getString(PREF_HOST_ADDRESS, null)
        if (!address.isNullOrBlank()) {
            try { adapter?.getRemoteDevice(address)?.let { hid?.disconnect(it) } } catch (_: Exception) { }
        }
        prefs.edit().remove(PREF_HOST_ADDRESS).remove(PREF_HOST_NAME).apply()
        connectedHost = null
        listener.onConnectionChanged(false, "")
        listener.onStatus("Saved TV cleared. Pair again from TV Bluetooth settings.")
    }

    fun sendCommand(command: String) {
        when (command) {
            "UP" -> sendKey(0x52)
            "DOWN" -> sendKey(0x51)
            "LEFT" -> sendKey(0x50)
            "RIGHT" -> sendKey(0x4F)
            "OK" -> sendKey(0x28)
            "BACK" -> sendKey(0x29)
            "HOME" -> sendConsumer(0x0223)
            "POWER_MENU" -> sendConsumer(0x0030)
            "VOL_UP" -> sendConsumer(0x00E9)
            "VOL_DOWN" -> sendConsumer(0x00EA)
            "MUTE" -> sendConsumer(0x00E2)
            else -> listener.onStatus("Unsupported remote command: $command")
        }
    }

    fun sendText(text: String) {
        if (!isConnected()) {
            listener.onStatus("Connect the TV from its Bluetooth settings first.")
            return
        }
        var time = 0L
        text.forEach { character ->
            val key = keyFor(character)
            if (key != null) {
                val (usage, modifier) = key
                handler.postDelayed({ sendKeyboardReport(usage, modifier) }, time)
                handler.postDelayed({ sendKeyboardReport(0, 0) }, time + 32)
                time += 68
            } else {
                time += 20
            }
        }
        listener.onStatus("Sending text to TV…")
    }

    private fun keyFor(character: Char): Pair<Int, Int>? {
        if (character in 'a'..'z') return (0x04 + character.code - 'a'.code) to 0
        if (character in 'A'..'Z') return (0x04 + character.code - 'A'.code) to 0x02
        if (character in '1'..'9') return (0x1E + character.code - '1'.code) to 0
        if (character == '0') return 0x27 to 0

        return when (character) {
            ' ' -> 0x2C to 0
            '\n', '\r' -> 0x28 to 0
            '\t' -> 0x2B to 0
            '-' -> 0x2D to 0
            '_' -> 0x2D to 0x02
            '=' -> 0x2E to 0
            '+' -> 0x2E to 0x02
            '[' -> 0x2F to 0
            '{' -> 0x2F to 0x02
            ']' -> 0x30 to 0
            '}' -> 0x30 to 0x02
            '\\' -> 0x31 to 0
            '|' -> 0x31 to 0x02
            ';' -> 0x33 to 0
            ':' -> 0x33 to 0x02
            '\'' -> 0x34 to 0
            '"' -> 0x34 to 0x02
            '`' -> 0x35 to 0
            '~' -> 0x35 to 0x02
            ',' -> 0x36 to 0
            '<' -> 0x36 to 0x02
            '.' -> 0x37 to 0
            '>' -> 0x37 to 0x02
            '/' -> 0x38 to 0
            '?' -> 0x38 to 0x02
            '!' -> 0x1E to 0x02
            '@' -> 0x1F to 0x02
            '#' -> 0x20 to 0x02
            '$' -> 0x21 to 0x02
            '%' -> 0x22 to 0x02
            '^' -> 0x23 to 0x02
            '&' -> 0x24 to 0x02
            '*' -> 0x25 to 0x02
            '(' -> 0x26 to 0x02
            ')' -> 0x27 to 0x02
            else -> null
        }
    }

    private fun sendKey(usage: Int, modifier: Int = 0) {
        if (!isConnected()) {
            listener.onStatus("TV is not connected. Pair Veya Remote from TV Bluetooth settings.")
            return
        }
        sendKeyboardReport(usage, modifier)
        handler.postDelayed({ sendKeyboardReport(0, 0) }, 45)
    }

    private fun sendKeyboardReport(usage: Int, modifier: Int) {
        val host = getConnectedHost() ?: return
        val report = byteArrayOf(
            modifier.toByte(), 0, usage.toByte(), 0, 0, 0, 0, 0
        )
        try {
            if (hid?.sendReport(host, 1, report) != true) {
                listener.onStatus("TV did not accept the keyboard report.")
            }
        } catch (e: Exception) {
            listener.onStatus("Could not send keyboard input: " + (e.message ?: "Bluetooth error"))
        }
    }

    private fun sendConsumer(usage: Int) {
        if (!isConnected()) {
            listener.onStatus("TV is not connected. Pair Veya Remote from TV Bluetooth settings.")
            return
        }
        sendConsumerReport(usage)
        handler.postDelayed({ sendConsumerReport(0) }, 45)
    }

    private fun sendConsumerReport(usage: Int) {
        val host = getConnectedHost() ?: return
        val report = byteArrayOf((usage and 0xff).toByte(), ((usage shr 8) and 0xff).toByte())
        try {
            if (hid?.sendReport(host, 2, report) != true) {
                listener.onStatus("TV did not accept the media-key report.")
            }
        } catch (e: Exception) {
            listener.onStatus("Could not send media key: " + (e.message ?: "Bluetooth error"))
        }
    }

    private fun getConnectedHost(): BluetoothDevice? {
        connectedHost?.let { return it }
        return try {
            val first = hid?.connectedDevices?.firstOrNull()
            connectedHost = first
            first
        } catch (_: Exception) {
            null
        }
    }

    private fun isConnected(): Boolean = getConnectedHost() != null

    private fun hasAdvertisePermission(): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_ADVERTISE) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun safeName(device: BluetoothDevice): String =
        try { device.name ?: "Bluetooth TV" } catch (_: Exception) { "Bluetooth TV" }

    fun close() {
        if (bondReceiverRegistered) {
            try { context.unregisterReceiver(bondReceiver) } catch (_: Exception) { }
            bondReceiverRegistered = false
        }
        try {
            if (registered) hid?.unregisterApp()
        } catch (_: Exception) { }
        try {
            hid?.let { adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, it) }
        } catch (_: Exception) { }
        hid = null
        registered = false
        connectedHost = null
        profileRequested = false
    }
}
