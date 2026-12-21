package com.veya.remote

import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class BleHidController(private val context: Context, private val listener: Listener) {
    interface Listener {
        fun onStatus(message: String)
        fun onConnectionChanged(connected: Boolean, deviceName: String)
    }

    companion object {
        private fun uuid16(n: Int) = UUID.fromString("0000%04X-0000-1000-8000-00805F9B34FB".format(n))
        private val HID = uuid16(0x1812)
        private val INFO = uuid16(0x2A4A)
        private val MAP = uuid16(0x2A4B)
        private val CONTROL = uuid16(0x2A4C)
        private val REPORT = uuid16(0x2A4D)
        private val MODE = uuid16(0x2A4E)
        private val BOOT_IN = uuid16(0x2A22)
        private val BOOT_OUT = uuid16(0x2A32)
        private val CCCD = uuid16(0x2902)
        private val REF = uuid16(0x2908)
        private val HID_INFO_VALUE = byteArrayOf(0x11, 0x01, 0x00, 0x02)
        private val MAP_VALUE = hex(
            "05 01 09 06 A1 01 85 01 " +
            "05 07 19 E0 29 E7 15 00 25 01 75 01 95 08 81 02 " +
            "95 01 75 08 81 01 " +
            "95 06 75 08 15 00 25 65 05 07 19 00 29 65 81 00 " +
            "95 05 75 01 05 08 19 01 29 05 91 02 95 01 75 03 91 01 C0 " +
            "05 0C 09 01 A1 01 85 02 15 00 26 FF 03 19 00 2A FF 03 75 10 95 01 81 00 C0"
        )
        private val OFF = byteArrayOf(0, 0)
        private val ON = byteArrayOf(1, 0)
    }

    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter = BluetoothAdapter.getDefaultAdapter()
    private val prefs = context.getSharedPreferences("veya_ble_hid", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private var server: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var serviceReady = false
    private var advertising = false
    private var peer: BluetoothDevice? = null
    private var keyboard: BluetoothGattCharacteristic? = null
    private var consumer: BluetoothGattCharacteristic? = null
    private var bootInput: BluetoothGattCharacteristic? = null
    private var protocolMode = true
    private val enabled = ConcurrentHashMap<String, Boolean>()

    private fun peerKey(device: BluetoothDevice, id: Int) = device.address + ":" + id
    private fun reportId(c: BluetoothGattCharacteristic): Int? = when {
        c === keyboard -> 1
        c === consumer -> 2
        c === bootInput -> 3
        else -> null
    }
    private fun subscribed(d: BluetoothDevice, c: BluetoothGattCharacteristic) =
        enabled[peerKey(d, reportId(c) ?: -1)] == true

    private val advCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            advertising = true
            listener.onStatus("BLE HID ready. On TV: Settings → Remotes & Accessories → Add accessory. Phone name: " + phoneName())
        }
        override fun onStartFailure(errorCode: Int) {
            advertising = false
            listener.onStatus("BLE advertising failed (code " + errorCode + "). Check BLE peripheral support and permissions.")
        }
    }

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            if (service.uuid != HID) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                serviceReady = true
                advertise()
            } else listener.onStatus("HID service registration failed: GATT " + status)
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothGatt.STATE_CONNECTED) {
                peer = device
                prefs.edit().putString("tv_address", device.address).putString("tv_name", safeName(device)).apply()
                stopAdvertising()
                listener.onConnectionChanged(true, safeName(device))
                listener.onStatus("BLE connected to " + safeName(device) + ". Bond: " + bondState(device) + ".")
            } else if (newState == BluetoothGatt.STATE_DISCONNECTED) {
                if (peer?.address == device.address) peer = null
                listener.onConnectionChanged(false, safeName(device))
                listener.onStatus("TV disconnected. Restarting connectable advertising for reconnect…")
                handler.postDelayed({ if (serviceReady && peer == null) advertise() }, 900)
            }
        }

        override fun onCharacteristicReadRequest(d: BluetoothDevice, id: Int, offset: Int, c: BluetoothGattCharacteristic) {
            val value = when {
                c.uuid == INFO -> HID_INFO_VALUE
                c.uuid == MAP -> MAP_VALUE
                c.uuid == MODE -> byteArrayOf(if (protocolMode) 1 else 0)
                c.uuid == REPORT && c === consumer -> byteArrayOf(0, 0)
                c.uuid == REPORT || c.uuid == BOOT_IN -> ByteArray(8)
                else -> c.value ?: ByteArray(0)
            }
            if (offset > value.size) server?.sendResponse(d, id, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
            else server?.sendResponse(d, id, BluetoothGatt.GATT_SUCCESS, offset, value.copyOfRange(offset, value.size))
        }

        override fun onDescriptorReadRequest(d: BluetoothDevice, id: Int, offset: Int, desc: BluetoothGattDescriptor) {
            val value = when (desc.uuid) {
                CCCD -> if (subscribed(d, desc.characteristic)) ON else OFF
                REF -> if (desc.characteristic === consumer) byteArrayOf(2, 1) else byteArrayOf(1, 1)
                else -> desc.value ?: ByteArray(0)
            }
            if (offset > value.size) server?.sendResponse(d, id, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
            else server?.sendResponse(d, id, BluetoothGatt.GATT_SUCCESS, offset, value.copyOfRange(offset, value.size))
        }

        override fun onDescriptorWriteRequest(d: BluetoothDevice, id: Int, desc: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, value: ByteArray) {
            if (desc.uuid == CCCD) {
                val isOn = value.size >= 2 && (value[0].toInt() and 1) == 1
                val reportId = reportId(desc.characteristic) ?: -1
                enabled[peerKey(d, reportId)] = isOn
                desc.value = value.copyOf()
            }
            if (responseNeeded) server?.sendResponse(d, id, BluetoothGatt.GATT_SUCCESS, 0, null)
        }

        override fun onCharacteristicWriteRequest(d: BluetoothDevice, id: Int, c: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray) {
            if (c.uuid == MODE && value.isNotEmpty()) protocolMode = value[0].toInt() != 0
            c.value = value.copyOf()
            if (responseNeeded) server?.sendResponse(d, id, BluetoothGatt.GATT_SUCCESS, 0, null)
        }
    }

    fun start() {
        val a = adapter
        if (a == null || !a.isEnabled) {
            listener.onStatus(if (a == null) "Bluetooth hardware unavailable." else "Turn Bluetooth on and retry.")
            return
        }
        try {
            advertiser = a.bluetoothLeAdvertiser
            if (advertiser == null) {
                listener.onStatus("This phone does not expose BLE peripheral advertising. BLE HID cannot start on this firmware.")
                return
            }
            if (server != null && serviceReady) { advertise(); return }
            listener.onStatus("Opening BLE GATT server and registering HID-over-GATT service…")
            server = manager.openGattServer(context, gattCallback)
            if (server == null) {
                listener.onStatus("Android could not open a BLE GATT server.")
                return
            }
            if (!server!!.addService(createService())) listener.onStatus("Android rejected HID GATT service.")
        } catch (e: SecurityException) {
            listener.onStatus("Allow Nearby devices / Bluetooth permissions, then retry.")
        } catch (e: Exception) {
            listener.onStatus("BLE start error: " + (e.message ?: "Bluetooth error"))
        }
    }

    private fun createService(): BluetoothGattService {
        val s = BluetoothGattService(HID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        s.addCharacteristic(BluetoothGattCharacteristic(INFO, BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED).apply { value = HID_INFO_VALUE })
        s.addCharacteristic(BluetoothGattCharacteristic(MAP, BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED).apply { value = MAP_VALUE })
        s.addCharacteristic(BluetoothGattCharacteristic(CONTROL, BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED))
        s.addCharacteristic(BluetoothGattCharacteristic(MODE,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED)
            .apply { value = byteArrayOf(1) })

        keyboard = reportCharacteristic(1).also { s.addCharacteristic(it) }
        consumer = reportCharacteristic(2).also { s.addCharacteristic(it) }
        bootInput = BluetoothGattCharacteristic(BOOT_IN,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED).apply {
                value = ByteArray(8)
                addDescriptor(newCccd())
            }
        s.addCharacteristic(bootInput!!)
        s.addCharacteristic(BluetoothGattCharacteristic(BOOT_OUT,
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED))
        return s
    }

    private fun reportCharacteristic(id: Int) = BluetoothGattCharacteristic(REPORT,
        BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
        BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED).apply {
            value = if (id == 1) ByteArray(8) else byteArrayOf(0, 0)
            addDescriptor(BluetoothGattDescriptor(REF, BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED).apply {
                value = byteArrayOf(id.toByte(), 1)
            })
            addDescriptor(newCccd())
        }

    private fun newCccd() = BluetoothGattDescriptor(CCCD,
        BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED or BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED)
        .apply { value = OFF.copyOf() }

    private fun advertise() {
        if (!serviceReady || advertising || peer != null) return
        try {
            val a = advertiser ?: adapter?.bluetoothLeAdvertiser ?: return
            advertiser = a
            val settings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(true).setTimeout(0).build()
            val data = AdvertiseData.Builder().addServiceUuid(ParcelUuid(HID)).build()
            val response = AdvertiseData.Builder().setIncludeDeviceName(true).build()
            a.startAdvertising(settings, data, response, advCallback)
        } catch (e: SecurityException) {
            listener.onStatus("Bluetooth Advertise permission is missing.")
        } catch (e: Exception) {
            listener.onStatus("BLE advertiser error: " + (e.message ?: "unknown error"))
        }
    }

    private fun stopAdvertising() {
        if (!advertising) return
        try { advertiser?.stopAdvertising(advCallback) } catch (_: Exception) { }
        advertising = false
    }

    fun reconnect() {
        if (peer != null) {
            listener.onStatus("Already connected to " + safeName(peer!!))
            return
        }
        if (!serviceReady) start() else advertise()
        listener.onStatus("Reconnect mode active. In HOGP the TV initiates the BLE connection; Veya is now advertising and waiting for the TV.")
    }

    fun sendCommand(command: String) {
        when (command) {
            "UP" -> sendKeyboard(0x52)
            "DOWN" -> sendKeyboard(0x51)
            "LEFT" -> sendKeyboard(0x50)
            "RIGHT" -> sendKeyboard(0x4F)
            "OK" -> sendKeyboard(0x28)
            "BACK" -> sendKeyboard(0x29)
            "HOME" -> sendConsumer(0x0223)
            "POWER" -> sendConsumer(0x0030)
            "MUTE" -> sendConsumer(0x00E2)
            "VOL_UP" -> sendConsumer(0x00E9)
            "VOL_DOWN" -> sendConsumer(0x00EA)
            "PLAY_PAUSE" -> sendConsumer(0x00CD)
            else -> listener.onStatus("Unsupported button: " + command)
        }
    }

    private fun sendKeyboard(usage: Int, modifier: Int = 0) {
        val d = peer ?: run { listener.onStatus("TV is not connected. Pair from TV Bluetooth settings."); return }
        val sent = sendReport(d, byteArrayOf(modifier.toByte(), 0, usage.toByte(), 0, 0, 0, 0, 0), 1)
        handler.postDelayed({ sendReport(d, ByteArray(8), 1) }, 55)
        if (!sent) listener.onStatus("TV has not subscribed to keyboard input notifications.")
    }

    private fun sendConsumer(usage: Int) {
        val d = peer ?: run { listener.onStatus("TV is not connected."); return }
        val value = byteArrayOf((usage and 255).toByte(), ((usage shr 8) and 255).toByte())
        val sent = sendReport(d, value, 2)
        handler.postDelayed({ sendReport(d, byteArrayOf(0, 0), 2) }, 55)
        if (!sent) listener.onStatus("TV has not subscribed to consumer-control notifications.")
    }

    private fun sendReport(d: BluetoothDevice, value: ByteArray, id: Int): Boolean {
        val g = server ?: return false
        val targets = mutableListOf<BluetoothGattCharacteristic>()
        if (id == 1) {
            keyboard?.let { if (subscribed(d, it)) targets.add(it) }
            bootInput?.let { if (subscribed(d, it)) targets.add(it) }
        } else consumer?.let { if (subscribed(d, it)) targets.add(it) }
        var ok = false
        targets.forEach {
            it.value = value.copyOf()
            try {
                @Suppress("DEPRECATION")
                if (g.notifyCharacteristicChanged(d, it, false)) ok = true
            } catch (_: Exception) { }
        }
        return ok
    }

    fun sendText(text: String) {
        if (peer == null) { listener.onStatus("Connect TV before sending text."); return }
        var delay = 0L
        text.forEach { ch ->
            val m = keyFor(ch)
            if (m != null) {
                handler.postDelayed({ sendKeyboard(m.first, m.second) }, delay)
                delay += 100
            }
        }
        listener.onStatus("Sending English keyboard input. Keep a TV text field focused.")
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
        val adv = try { a.bluetoothLeAdvertiser != null } catch (_: Exception) { false }
        val bonded = try { a.bondedDevices.joinToString { safeName(it) + " / " + bondState(it) } } catch (_: Exception) { "permission unavailable" }
        return "Device: " + Build.MANUFACTURER + " " + Build.MODEL +
            "\nAndroid API: " + Build.VERSION.SDK_INT +
            "\nBluetooth enabled: " + a.isEnabled +
            "\nBLE feature: " + context.packageManager.hasSystemFeature("android.hardware.bluetooth_le") +
            "\nBLE advertiser: " + adv +
            "\nGATT server: " + (server != null) +
            "\nHID service ready: " + serviceReady +
            "\nAdvertising: " + advertising +
            "\nConnected device: " + (peer?.let { safeName(it) } ?: "none") +
            "\nSaved TV: " + prefs.getString("tv_name", "none") +
            "\nPaired devices: " + bonded
    }

    private fun phoneName() = try { adapter?.name ?: "Android phone" } catch (_: Exception) { "Android phone" }
    private fun safeName(d: BluetoothDevice) = try { d.name ?: "Bluetooth TV" } catch (_: Exception) { "Bluetooth device" }
    private fun bondState(d: BluetoothDevice) = try {
        when (d.bondState) {
            BluetoothDevice.BOND_BONDED -> "bonded"
            BluetoothDevice.BOND_BONDING -> "bonding"
            else -> "not bonded"
        }
    } catch (_: Exception) { "unknown" }

    fun close() {
        stopAdvertising()
        handler.removeCallbacksAndMessages(null)
        try { server?.clearServices() } catch (_: Exception) { }
        try { server?.close() } catch (_: Exception) { }
        server = null
        peer = null
        serviceReady = false
        enabled.clear()
    }

    private fun hex(text: String) = text.trim().split(Regex("\\s+"))
        .filter { it.isNotBlank() }.map { it.toInt(16).toByte() }.toByteArray()
}
