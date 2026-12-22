package com.veya.remote

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executor

/**
 * Bluetooth Classic HID controller.
 *
 * The phone registers itself with Android's HID Device profile and connects
 * to an already-bonded TV as a standard Bluetooth keyboard / remote.
 */
class ClassicHidController(
    private val context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onStatus(message: String)
        fun onConnectionChanged(connected: Boolean, deviceName: String)
        fun onPairedDevicesFound(devices: List<BluetoothDevice>)
    }

    companion object {
        private const val PREFS = "veya_classic_hid"
        private const val PREF_TV_ADDRESS = "tv_address"
        private const val PREF_TV_NAME = "tv_name"

        // Report ID 1 = standard 8-byte keyboard input report.
        // Report ID 2 = 16-bit Consumer Control input report.
        private val REPORT_DESCRIPTOR = hex(
            "05 01 09 06 A1 01 " +
            "85 01 " +
            "05 07 19 E0 29 E7 15 00 25 01 75 01 95 08 81 02 " +
            "95 01 75 08 81 01 " +
            "95 06 75 08 15 00 25 65 05 07 19 00 29 65 81 00 " +
            "95 05 75 01 05 08 19 01 29 05 91 02 " +
            "95 01 75 03 91 01 C0 " +
            "05 0C 09 01 A1 01 " +
            "85 02 15 00 26 FF 03 19 00 2A FF 03 75 10 95 01 81 00 C0"
        )

        private fun hex(text: String): ByteArray =
            text.trim().split(Regex("\\s+"))
                .filter { it.isNotBlank() }
                .map { it.toInt(16).toByte() }
                .toByteArray()
    }

    private val adapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val callbackExecutor = Executor { command -> handler.post(command) }

    @Volatile private var hidDevice: BluetoothHidDevice? = null
    @Volatile private var appRegistered = false
    @Volatile private var registrationRequested = false
    @Volatile private var profileRequestStarted = false
    @Volatile private var connectedHost: BluetoothDevice? = null
    @Volatile private var selectedHost: BluetoothDevice? = null
    @Volatile private var protocolMode = BluetoothHidDevice.PROTOCOL_REPORT_MODE
    @Volatile private var lastEvent = "Not started"
    @Volatile private var lastReport = "none"
    @Volatile private var reportAttempts = 0
    @Volatile private var reportsAccepted = 0

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile != BluetoothProfile.HID_DEVICE) return
            hidDevice = proxy as? BluetoothHidDevice
            profileRequestStarted = false
            lastEvent = "HID_DEVICE profile proxy connected"
            if (hidDevice == null) {
                listener.onStatus("Android returned an invalid Bluetooth HID Device profile.")
                return
            }
            listener.onStatus("Bluetooth Classic HID profile available. Registering Veya as a remote…")
            ensureRegistered()
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.HID_DEVICE) {
                hidDevice = null
                appRegistered = false
                registrationRequested = false
                connectedHost = null
                lastEvent = "HID_DEVICE profile disconnected"
                listener.onConnectionChanged(false, selectedHost?.let(::safeName) ?: "TV")
                listener.onStatus("Android disconnected the HID profile. Tap Start / Reconnect.")
            }
        }
    }

    private val hidCallback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            appRegistered = registered
            registrationRequested = false
            lastEvent = "HID app registered=$registered" +
                (pluggedDevice?.let { " pluggedHost=${safeName(it)}" } ?: "")

            if (registered) {
                listener.onStatus("Classic Bluetooth HID is ready. Choose your paired Mi TV using Start / Reconnect.")
                val savedAddress = prefs.getString(PREF_TV_ADDRESS, null)
                if (!savedAddress.isNullOrBlank()) {
                    val saved = try { adapter?.getRemoteDevice(savedAddress) } catch (_: Exception) { null }
                    if (saved != null && saved.bondState == BluetoothDevice.BOND_BONDED) {
                        connectTo(saved.address)
                    }
                }
            } else {
                connectedHost = null
                listener.onStatus("Classic HID registration is inactive. Keep Veya open in the foreground and retry.")
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            lastEvent = "HID connection ${safeName(device)}: ${stateLabel(state)}"
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    connectedHost = device
                    selectedHost = device
                    prefs.edit()
                        .putString(PREF_TV_ADDRESS, device.address)
                        .putString(PREF_TV_NAME, safeName(device))
                        .apply()
                    listener.onConnectionChanged(true, safeName(device))
                    listener.onStatus("Connected to ${safeName(device)} using Bluetooth Classic HID.")
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    if (connectedHost?.address == device.address) connectedHost = null
                    listener.onConnectionChanged(false, safeName(device))
                    listener.onStatus("Bluetooth HID disconnected from ${safeName(device)}. Tap Reconnect.")
                }
                BluetoothProfile.STATE_CONNECTING ->
                    listener.onStatus("Connecting to ${safeName(device)} using Bluetooth HID…")
                BluetoothProfile.STATE_DISCONNECTING ->
                    listener.onStatus("Disconnecting from ${safeName(device)}…")
            }
        }

        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            val report = when (id.toInt() and 0xFF) {
                1 -> ByteArray(8)
                2 -> byteArrayOf(0, 0)
                else -> {
                    try { hidDevice?.reportError(device, BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID) } catch (_: Exception) { }
                    lastEvent = "GET_REPORT unsupported id=${id.toInt() and 0xFF}"
                    return
                }
            }
            try {
                val ok = hidDevice?.replyReport(device, type, id, report) == true
                lastEvent = "GET_REPORT id=${id.toInt() and 0xFF} replied=$ok"
            } catch (e: Exception) {
                lastEvent = "GET_REPORT failed: ${e.message ?: e.javaClass.simpleName}"
            }
        }

        override fun onSetProtocol(device: BluetoothDevice, protocol: Byte) {
            protocolMode = protocol
            lastEvent = "SET_PROTOCOL mode=${if (protocol == BluetoothHidDevice.PROTOCOL_BOOT_MODE) "BOOT" else "REPORT"}"
        }

        override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) {
            lastEvent = "SET_REPORT type=$type id=${id.toInt() and 0xFF} bytes=${data.size}"
        }

        override fun onVirtualCableUnplug(device: BluetoothDevice) {
            connectedHost = null
            lastEvent = "Virtual cable unplugged by ${safeName(device)}"
            listener.onConnectionChanged(false, safeName(device))
            listener.onStatus("TV removed the Bluetooth HID connection. Pair again from TV settings if needed.")
        }
    }

    fun start() {
        val a = adapter
        if (a == null) {
            listener.onStatus("Bluetooth hardware is not available on this phone.")
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            listener.onStatus("Bluetooth Classic HID requires Android 9 or newer.")
            return
        }
        try {
            if (!a.isEnabled) {
                listener.onStatus("Turn Bluetooth on, then tap Start / Reconnect.")
                return
            }
            if (hidDevice != null) {
                ensureRegistered()
                return
            }
            if (profileRequestStarted) return
            profileRequestStarted = true
            listener.onStatus("Opening Android Bluetooth Classic HID profile…")
            val requested = a.getProfileProxy(context, profileListener, BluetoothProfile.HID_DEVICE)
            if (!requested) {
                profileRequestStarted = false
                lastEvent = "getProfileProxy returned false"
                listener.onStatus("This phone's firmware did not provide the Bluetooth HID Device profile. Classic HID is unavailable.")
            }
        } catch (e: SecurityException) {
            profileRequestStarted = false
            listener.onStatus("Bluetooth permission denied. Allow Nearby devices / Bluetooth access and retry.")
        } catch (e: Exception) {
            profileRequestStarted = false
            lastEvent = "Profile start error: ${e.message ?: e.javaClass.simpleName}"
            listener.onStatus("Could not start Bluetooth HID: ${e.message ?: "unknown error"}")
        }
    }

    /** Call when the activity returns to the foreground; Android unregisters HID apps in background. */
    fun ensureRegistered() {
        val proxy = hidDevice ?: run {
            start()
            return
        }
        if (appRegistered || registrationRequested) return
        try {
            val sdp = BluetoothHidDeviceAppSdpSettings(
                "Veya Remote",
                "Bluetooth TV Remote",
                "Veya",
                (BluetoothHidDevice.SUBCLASS1_KEYBOARD.toInt() or
                    BluetoothHidDevice.SUBCLASS2_REMOTE_CONTROL.toInt()).toByte(),
                REPORT_DESCRIPTOR
            )
            registrationRequested = true
            val accepted = proxy.registerApp(sdp, null, null, callbackExecutor, hidCallback)
            lastEvent = "registerApp request accepted=$accepted"
            if (!accepted) {
                registrationRequested = false
                listener.onStatus("Android rejected Classic HID registration. Check the phone's Bluetooth HID Device support.")
            } else {
                listener.onStatus("Registering Veya as a Bluetooth Keyboard / Remote…")
            }
        } catch (e: SecurityException) {
            registrationRequested = false
            listener.onStatus("Bluetooth Connect permission is required for Classic HID.")
        } catch (e: Exception) {
            registrationRequested = false
            lastEvent = "registerApp error: ${e.message ?: e.javaClass.simpleName}"
            listener.onStatus("Classic HID registration failed: ${e.message ?: "unknown error"}")
        }
    }

    fun reconnect() {
        if (!appRegistered) {
            listener.onStatus("Classic HID is not ready yet. Wait for registration, then tap Start / Reconnect again.")
            ensureRegistered()
            return
        }
        val active = connectedHost
        if (active != null) {
            listener.onStatus("Already connected to ${safeName(active)} using Bluetooth Classic HID.")
            return
        }

        val paired = try {
            adapter?.bondedDevices?.toList().orEmpty().sortedBy {
                val name = safeName(it).lowercase()
                if (name.contains("tv")) "0$name" else "1$name"
            }
        } catch (e: SecurityException) {
            listener.onStatus("Allow Bluetooth permission to view paired devices.")
            return
        }

        if (paired.isEmpty()) {
            listener.onStatus("No paired Bluetooth devices found. Pair the phone with the TV from TV Bluetooth settings first.")
            return
        }

        val savedAddress = prefs.getString(PREF_TV_ADDRESS, null)
        val saved = paired.firstOrNull { it.address == savedAddress }
        if (saved != null) {
            connectTo(saved.address)
        } else {
            listener.onPairedDevicesFound(paired)
        }
    }

    fun connectTo(address: String) {
        val proxy = hidDevice
        if (proxy == null || !appRegistered) {
            listener.onStatus("Bluetooth Classic HID is still starting. Wait a moment and retry.")
            ensureRegistered()
            return
        }
        try {
            val device = adapter?.getRemoteDevice(address)
            if (device == null) {
                listener.onStatus("The selected Bluetooth device could not be found.")
                return
            }
            if (device.bondState != BluetoothDevice.BOND_BONDED) {
                listener.onStatus("Pair this device with the TV first, then return to Veya.")
                return
            }
            selectedHost = device
            prefs.edit().putString(PREF_TV_ADDRESS, device.address).putString(PREF_TV_NAME, safeName(device)).apply()
            val accepted = proxy.connect(device)
            lastEvent = "connect request to ${safeName(device)} accepted=$accepted"
            if (accepted) {
                listener.onStatus("Connection request sent to ${safeName(device)}. Waiting for HID connection callback…")
            } else {
                listener.onStatus("Android did not accept the HID connection request for ${safeName(device)}.")
            }
        } catch (e: SecurityException) {
            listener.onStatus("Bluetooth Connect permission is required to connect to the TV.")
        } catch (e: Exception) {
            lastEvent = "connect error: ${e.message ?: e.javaClass.simpleName}"
            listener.onStatus("Could not connect to TV: ${e.message ?: "unknown error"}")
        }
    }

    fun sendCommand(command: String) {
        when (command) {
            "UP" -> sendKeyboard(0x52)
            "DOWN" -> sendKeyboard(0x51)
            "LEFT" -> sendKeyboard(0x50)
            "RIGHT" -> sendKeyboard(0x4F)
            "OK" -> sendKeyboard(0x28)
            "BACK" -> sendKeyboard(0x29)
            "MENU" -> sendConsumer(0x0040)
            "HOME" -> sendConsumer(0x0223)
            "POWER" -> sendConsumer(0x0030)
            "MUTE" -> sendConsumer(0x00E2)
            "VOL_UP" -> sendConsumer(0x00E9)
            "VOL_DOWN" -> sendConsumer(0x00EA)
            "PLAY_PAUSE" -> sendConsumer(0x00CD)
            else -> listener.onStatus("Unsupported button: $command")
        }
    }

    private fun sendKeyboard(usage: Int, modifier: Int = 0) {
        val device = connectedHost ?: run {
            listener.onStatus("TV is not connected through Bluetooth Classic HID.")
            return
        }
        val press = byteArrayOf(modifier.toByte(), 0, usage.toByte(), 0, 0, 0, 0, 0)
        sendReport(device, 1, press)
        handler.postDelayed({ sendReport(device, 1, ByteArray(8)) }, 65)
    }

    private fun sendConsumer(usage: Int) {
        val device = connectedHost ?: run {
            listener.onStatus("TV is not connected through Bluetooth Classic HID.")
            return
        }
        val press = byteArrayOf((usage and 0xFF).toByte(), ((usage shr 8) and 0xFF).toByte())
        sendReport(device, 2, press)
        handler.postDelayed({ sendReport(device, 2, byteArrayOf(0, 0)) }, 65)
    }

    private fun sendReport(device: BluetoothDevice, reportId: Int, data: ByteArray) {
        val proxy = hidDevice ?: run {
            lastReport = "NOT_SENT: HID profile unavailable"
            return
        }
        reportAttempts++
        try {
            val accepted = proxy.sendReport(device, reportId, data)
            if (accepted) reportsAccepted++
            lastReport = "reportId=$reportId acceptedByAndroid=$accepted bytes=${data.size}"
            if (!accepted) listener.onStatus("Android did not accept HID report $reportId. Check TV connection and HID registration.")
        } catch (e: SecurityException) {
            lastReport = "permission denied: ${e.message ?: "Bluetooth Connect"}"
            listener.onStatus("Bluetooth Connect permission is required to send remote buttons.")
        } catch (e: Exception) {
            lastReport = "sendReport error: ${e.message ?: e.javaClass.simpleName}"
            listener.onStatus("Could not send Bluetooth HID report: ${e.message ?: "unknown error"}")
        }
    }

    fun sendText(text: String) {
        if (connectedHost == null) {
            listener.onStatus("Connect the TV before sending text.")
            return
        }
        var delay = 0L
        text.forEach { char ->
            val mapping = keyFor(char)
            if (mapping != null) {
                handler.postDelayed({ sendKeyboard(mapping.first, mapping.second) }, delay)
                delay += 115
            }
        }
        listener.onStatus("Sending standard English keyboard input. Keep a text field focused on the TV.")
    }

    private fun keyFor(c: Char): Pair<Int, Int>? {
        if (c in 'a'..'z') return (4 + c.code - 'a'.code) to 0
        if (c in 'A'..'Z') return (4 + c.code - 'A'.code) to 2
        if (c in '1'..'9') return (0x1E + c.code - '1'.code) to 0
        if (c == '0') return 0x27 to 0
        return when (c) {
            ' ' -> 0x2C to 0
            '\n', '\r' -> 0x28 to 0
            '-' -> 0x2D to 0
            '_' -> 0x2D to 2
            '=' -> 0x2E to 0
            '+' -> 0x2E to 2
            '.' -> 0x37 to 0
            ',' -> 0x36 to 0
            '/' -> 0x38 to 0
            '?' -> 0x38 to 2
            else -> null
        }
    }

    fun diagnostics(): String {
        val a = adapter ?: return "Bluetooth adapter not available."
        val profile = hidDevice != null
        val connected = connectedHost
        val paired = try {
            a.bondedDevices.joinToString("\n") {
                "${safeName(it)} / ${it.address} / ${bondLabel(it.bondState)}"
            }.ifBlank { "none" }
        } catch (e: Exception) {
            "unavailable: ${e.message ?: "permission error"}"
        }
        val profileConnected = try {
            hidDevice?.connectedDevices?.joinToString { "${safeName(it)} / ${it.address}" }?.ifBlank { "none" } ?: "unavailable"
        } catch (e: Exception) {
            "unavailable: ${e.message ?: "profile error"}"
        }
        val selectedBond = try {
            selectedHost?.let { bondLabel(it.bondState) } ?: "not selected"
        } catch (_: Exception) { "unknown" }

        return "Device: ${Build.MANUFACTURER} ${Build.MODEL}" +
            "\nAndroid API: ${Build.VERSION.SDK_INT}" +
            "\nBluetooth enabled: ${a.isEnabled}" +
            "\nClassic HID API level: 28+" +
            "\nHID Device profile proxy: $profile" +
            "\nHID app registered: $appRegistered" +
            "\nHID registration requested: $registrationRequested" +
            "\nSelected TV: ${selectedHost?.let { safeName(it) } ?: "none"}" +
            "\nSelected TV address: ${selectedHost?.address ?: "none"}" +
            "\nSelected TV bond state: $selectedBond" +
            "\nHID connected host: ${connected?.let { safeName(it) + " / " + it.address } ?: "NONE"}" +
            "\nHID profile connected devices: $profileConnected" +
            "\nLast HID event: $lastEvent" +
            "\nLast report: $lastReport" +
            "\nReport attempts: $reportAttempts" +
            "\nReports accepted by Android: $reportsAccepted" +
            "\nProtocol mode: ${if (protocolMode == BluetoothHidDevice.PROTOCOL_BOOT_MODE) "BOOT" else "REPORT"}" +
            "\nSaved TV: ${prefs.getString(PREF_TV_NAME, "none")}" +
            "\nSaved TV address: ${prefs.getString(PREF_TV_ADDRESS, "none")}" +
            "\nPaired devices:\n$paired"
    }

    private fun stateLabel(state: Int): String = when (state) {
        BluetoothProfile.STATE_CONNECTED -> "CONNECTED"
        BluetoothProfile.STATE_CONNECTING -> "CONNECTING"
        BluetoothProfile.STATE_DISCONNECTED -> "DISCONNECTED"
        BluetoothProfile.STATE_DISCONNECTING -> "DISCONNECTING"
        else -> "UNKNOWN($state)"
    }

    private fun bondLabel(state: Int): String = when (state) {
        BluetoothDevice.BOND_BONDED -> "BONDED"
        BluetoothDevice.BOND_BONDING -> "BONDING"
        BluetoothDevice.BOND_NONE -> "NONE"
        else -> "UNKNOWN($state)"
    }

    private fun safeName(device: BluetoothDevice): String =
        try { device.name ?: "Bluetooth device" } catch (_: Exception) { "Bluetooth device" }

    fun close() {
        handler.removeCallbacksAndMessages(null)
        try {
            if (appRegistered) hidDevice?.unregisterApp()
        } catch (_: Exception) { }
        appRegistered = false
        registrationRequested = false
        connectedHost = null
        val proxy = hidDevice
        hidDevice = null
        try {
            if (proxy != null && adapter != null) adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, proxy)
        } catch (_: Exception) { }
    }
}
