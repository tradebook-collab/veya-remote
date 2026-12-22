package com.veya.remote

import android.bluetooth.*
import android.bluetooth.le.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
        private val BATTERY_SERVICE = uuid16(0x180F)
        private val BATTERY_LEVEL = uuid16(0x2A19)
        private val DEVICE_INFO_SERVICE = uuid16(0x180A)
        private val MANUFACTURER_NAME = uuid16(0x2A29)
        private val MODEL_NUMBER = uuid16(0x2A24)
        private val PNP_ID = uuid16(0x2A50)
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

        private fun hex(text: String) = text.trim().split(Regex("\\s+"))
            .filter { it.isNotBlank() }.map { it.toInt(16).toByte() }.toByteArray()
    }

    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter = BluetoothAdapter.getDefaultAdapter()
    private val prefs = context.getSharedPreferences("veya_ble_hid", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private var server: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var serviceReady = false
    private var servicesToAdd: List<BluetoothGattService> = emptyList()
    private var serviceAddIndex = 0
    private var advertising = false
    private var peer: BluetoothDevice? = null
    private var keyboard: BluetoothGattCharacteristic? = null
    private var consumer: BluetoothGattCharacteristic? = null
    private var bootInput: BluetoothGattCharacteristic? = null
    private var keyboardOutput: BluetoothGattCharacteristic? = null
    private var protocolMode = true
    private val enabled = ConcurrentHashMap<String, Boolean>()
    @Volatile private var lastGattEvent = "No GATT callback received"
    @Volatile private var lastGattStatus = "none"
    @Volatile private var lastCccdEvent = "none"
    @Volatile private var lastReadEvent = "none"
    @Volatile private var lastWriteEvent = "none"
    @Volatile private var lastNotificationEvent = "none"
    @Volatile private var lastBondEvent = "none"
    @Volatile private var notificationAttempts = 0
    @Volatile private var notificationAccepted = 0
    private var monitorReceiverRegistered = false

    private val monitorReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }
            val name = device?.let { safeName(it) } ?: "unknown device"
            when (intent.action) {
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
                    lastBondEvent = name + " bond=" + bondLabel(state)
                    listener.onStatus("Bluetooth bond update: " + lastBondEvent)
                }
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    lastBondEvent = name + " ACL_CONNECTED (not proof of GATT HID)"
                    listener.onStatus("Bluetooth ACL link detected for " + name + ". Checking GATT HID separately.")
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    lastBondEvent = name + " ACL_DISCONNECTED"
                    listener.onStatus("Bluetooth ACL link disconnected for " + name + ".")
                }
            }
        }
    }

    private fun bondLabel(state: Int) = when (state) {
        BluetoothDevice.BOND_BONDED -> "BONDED"
        BluetoothDevice.BOND_BONDING -> "BONDING"
        BluetoothDevice.BOND_NONE -> "NONE"
        else -> "UNKNOWN($state)"
    }

    private fun connectionLabel(state: Int): String = when (state) {
        BluetoothProfile.STATE_CONNECTED -> "CONNECTED"
        BluetoothProfile.STATE_CONNECTING -> "CONNECTING"
        BluetoothProfile.STATE_DISCONNECTED -> "DISCONNECTED"
        BluetoothProfile.STATE_DISCONNECTING -> "DISCONNECTING"
        else -> "UNKNOWN($state)"
    }

    private fun statusLabel(status: Int): String = when (status) {
        BluetoothGatt.GATT_SUCCESS -> "GATT_SUCCESS"
        BluetoothGatt.GATT_FAILURE -> "GATT_FAILURE"
        BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION -> "INSUFFICIENT_AUTHENTICATION"
        BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION -> "INSUFFICIENT_ENCRYPTION"
        BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED -> "REQUEST_NOT_SUPPORTED"
        else -> "GATT_STATUS"
    }

    private fun registerMonitorReceiver() {
        if (monitorReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(monitorReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else {
                @Suppress("DEPRECATION")
                context.registerReceiver(monitorReceiver, filter)
            }
            monitorReceiverRegistered = true
        } catch (e: Exception) {
            lastBondEvent = "receiver registration failed: " + (e.message ?: "unknown")
        }
    }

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
            lastGattEvent = "SERVICE_ADDED uuid=" + service.uuid
            lastGattStatus = statusLabel(status) + " (" + status + ")"
            if (status != BluetoothGatt.GATT_SUCCESS) {
                listener.onStatus("GATT service registration failed for " + service.uuid + ": " + status)
                return
            }
            serviceAddIndex++
            if (serviceAddIndex >= servicesToAdd.size) {
                serviceReady = true
                advertise()
            } else addNextService()
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            lastGattEvent = "CONNECTION_STATE device=" + safeName(device) + " state=" + connectionLabel(newState)
            lastGattStatus = statusLabel(status) + " (" + status + ")"
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                peer = device
                prefs.edit().putString("tv_address", device.address).putString("tv_name", safeName(device)).apply()
                stopAdvertising()
                listener.onConnectionChanged(true, safeName(device))
                listener.onStatus("GATT connected to " + safeName(device) + ". Bond: " + bondState(device) + ".")
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                if (peer?.address == device.address) peer = null
                enabled.keys.removeAll { it.startsWith(device.address + ":") }
                listener.onConnectionChanged(false, safeName(device))
                listener.onStatus("GATT disconnected from " + safeName(device) + " • " + statusLabel(status) + " (" + status + "). Restarting advertising…")
                handler.postDelayed({ if (serviceReady && peer == null) advertise() }, 900)
            } else if (newState == BluetoothProfile.STATE_CONNECTING) {
                listener.onStatus("GATT connection is being established with " + safeName(device) + "…")
            } else {
                listener.onStatus("GATT state: " + connectionLabel(newState) + " • " + statusLabel(status) + " (" + status + ")")
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            lastGattEvent = "MTU_CHANGED device=" + safeName(device) + " mtu=" + mtu
        }

        override fun onPhyUpdate(device: BluetoothDevice, txPhy: Int, rxPhy: Int, status: Int) {
            lastGattEvent = "PHY_UPDATE tx=" + txPhy + " rx=" + rxPhy
            lastGattStatus = statusLabel(status) + " (" + status + ")"
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            lastNotificationEvent = "callback device=" + safeName(device) + " status=" + statusLabel(status) + " (" + status + ")"
            if (status == BluetoothGatt.GATT_SUCCESS) notificationAccepted++
        }

        override fun onCharacteristicReadRequest(d: BluetoothDevice, id: Int, offset: Int, c: BluetoothGattCharacteristic) {
            lastReadEvent = "device=" + safeName(d) + " uuid=" + c.uuid + " offset=" + offset
            val value = when {
                c.uuid == INFO -> HID_INFO_VALUE
                c.uuid == MAP -> MAP_VALUE
                c.uuid == MODE -> byteArrayOf(if (protocolMode) 1 else 0)
                c.uuid == REPORT && c === consumer -> byteArrayOf(0, 0)
                c.uuid == REPORT && c === keyboardOutput -> byteArrayOf(0)
                c.uuid == REPORT || c.uuid == BOOT_IN -> ByteArray(8)
                else -> c.value ?: ByteArray(0)
            }
            if (offset > value.size) server?.sendResponse(d, id, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
            else server?.sendResponse(d, id, BluetoothGatt.GATT_SUCCESS, offset, value.copyOfRange(offset, value.size))
        }

        override fun onDescriptorReadRequest(d: BluetoothDevice, id: Int, offset: Int, desc: BluetoothGattDescriptor) {
            val value = when (desc.uuid) {
                CCCD -> if (subscribed(d, desc.characteristic)) ON else OFF
                REF -> when (desc.characteristic) {
                    consumer -> byteArrayOf(2, 1)
                    keyboardOutput -> byteArrayOf(1, 2)
                    else -> byteArrayOf(1, 1)
                }
                else -> desc.value ?: ByteArray(0)
            }
            if (offset > value.size) server?.sendResponse(d, id, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
            else server?.sendResponse(d, id, BluetoothGatt.GATT_SUCCESS, offset, value.copyOfRange(offset, value.size))
        }

        override fun onDescriptorWriteRequest(d: BluetoothDevice, id: Int, desc: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray) {
            if (desc.uuid == CCCD) {
                val isOn = value.size >= 2 && (value[0].toInt() and 1) == 1
                val reportId = reportId(desc.characteristic) ?: -1
                enabled[peerKey(d, reportId)] = isOn
                desc.value = value.copyOf()
                lastCccdEvent = "device=" + safeName(d) + " reportId=" + reportId + " notify=" + isOn +
                    " value=" + value.joinToString("") { "%02X".format(it) }
            } else {
                lastCccdEvent = "descriptor write uuid=" + desc.uuid + " value=" +
                    value.joinToString("") { "%02X".format(it) }
            }
            if (responseNeeded) server?.sendResponse(d, id, BluetoothGatt.GATT_SUCCESS, 0, null)
        }

        override fun onCharacteristicWriteRequest(d: BluetoothDevice, id: Int, c: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray) {
            if (c.uuid == MODE && value.isNotEmpty()) protocolMode = value[0].toInt() != 0
            c.value = value.copyOf()
            lastWriteEvent = "device=" + safeName(d) + " uuid=" + c.uuid + " bytes=" +
                value.joinToString("") { "%02X".format(it) } + " response=" + responseNeeded
            if (responseNeeded) server?.sendResponse(d, id, BluetoothGatt.GATT_SUCCESS, 0, null)
        }
    }

    fun start() {
        registerMonitorReceiver()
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
            servicesToAdd = createServices()
            serviceAddIndex = 0
            addNextService()
        } catch (e: SecurityException) {
            listener.onStatus("Allow Nearby devices / Bluetooth permissions, then retry.")
        } catch (e: Exception) {
            listener.onStatus("BLE start error: " + (e.message ?: "Bluetooth error"))
        }
    }

    private fun addNextService() {
        val next = servicesToAdd.getOrNull(serviceAddIndex) ?: run {
            serviceReady = true
            advertise()
            return
        }
        if (server?.addService(next) != true) {
            listener.onStatus("Android rejected GATT service " + next.uuid)
        }
    }

    private fun createServices(): List<BluetoothGattService> {
        val hid = BluetoothGattService(HID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        hid.addCharacteristic(BluetoothGattCharacteristic(INFO, BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED).apply { value = HID_INFO_VALUE })
        hid.addCharacteristic(BluetoothGattCharacteristic(MAP, BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED).apply { value = MAP_VALUE })
        hid.addCharacteristic(BluetoothGattCharacteristic(CONTROL, BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED))
        hid.addCharacteristic(BluetoothGattCharacteristic(MODE,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED)
            .apply { value = byteArrayOf(1) })

        keyboard = reportCharacteristic(1, 1).also { hid.addCharacteristic(it) }
        consumer = reportCharacteristic(2, 1).also { hid.addCharacteristic(it) }
        keyboardOutput = reportCharacteristic(1, 2).also { hid.addCharacteristic(it) }
        bootInput = BluetoothGattCharacteristic(BOOT_IN,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED).apply {
                value = ByteArray(8)
                addDescriptor(newCccd())
            }
        hid.addCharacteristic(bootInput!!)
        hid.addCharacteristic(BluetoothGattCharacteristic(BOOT_OUT,
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED))

        val battery = BluetoothGattService(BATTERY_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        battery.addCharacteristic(BluetoothGattCharacteristic(BATTERY_LEVEL,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ).apply { value = byteArrayOf(100) })

        val deviceInfo = BluetoothGattService(DEVICE_INFO_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        deviceInfo.addCharacteristic(readOnlyString(MANUFACTURER_NAME, "Veya"))
        deviceInfo.addCharacteristic(readOnlyString(MODEL_NUMBER, "Veya BLE HID Remote"))
        deviceInfo.addCharacteristic(BluetoothGattCharacteristic(PNP_ID,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ).apply {
                value = byteArrayOf(2, 0xFF.toByte(), 0xFF.toByte(), 0x01, 0x00, 0x01, 0x00)
            })
        return listOf(hid, battery, deviceInfo)
    }

    private fun readOnlyString(uuid: UUID, text: String) = BluetoothGattCharacteristic(
        uuid, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ
    ).apply { value = text.toByteArray(Charsets.UTF_8) }

    private fun reportCharacteristic(id: Int, type: Int) = BluetoothGattCharacteristic(
        REPORT,
        if (type == 1) BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY
        else BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
        if (type == 1) BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED
        else BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED
    ).apply {
        value = when {
            type == 2 -> byteArrayOf(0)
            id == 1 -> ByteArray(8)
            else -> byteArrayOf(0, 0)
        }
        addDescriptor(BluetoothGattDescriptor(REF, BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED).apply {
            value = byteArrayOf(id.toByte(), type.toByte())
        })
        if (type == 1) addDescriptor(newCccd())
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
        val g = server ?: run {
            lastNotificationEvent = "NOT_SENT: GATT server is closed"
            return false
        }
        notificationAttempts++
        val targets = mutableListOf<BluetoothGattCharacteristic>()
        if (id == 1) {
            keyboard?.let { if (subscribed(d, it)) targets.add(it) }
            bootInput?.let { if (subscribed(d, it)) targets.add(it) }
        } else consumer?.let { if (subscribed(d, it)) targets.add(it) }

        if (targets.isEmpty()) {
            lastNotificationEvent = "NOT_SENT: reportId=" + id + " • TV has not enabled CCCD notification"
            return false
        }
        var accepted = 0
        targets.forEach { characteristic ->
            characteristic.value = value.copyOf()
            try {
                @Suppress("DEPRECATION")
                if (g.notifyCharacteristicChanged(d, characteristic, false)) accepted++
            } catch (e: Exception) {
                lastNotificationEvent = "notify exception: " + (e.message ?: e.javaClass.simpleName)
            }
        }
        notificationAccepted += accepted
        val ok = accepted > 0
        lastNotificationEvent = "reportId=" + id + " acceptedByAndroid=" + ok +
            " targets=" + targets.size + " callsAccepted=" + accepted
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
        val bonded = try {
            a.bondedDevices.joinToString("\n") {
                safeName(it) + " / " + it.address + " / " + bondLabel(it.bondState)
            }
        } catch (e: Exception) { "permission unavailable: " + (e.message ?: "unknown") }
        val connectedGattPeers = try {
            manager.getConnectedDevices(BluetoothProfile.GATT_SERVER).joinToString {
                safeName(it) + " / " + it.address
            }.ifBlank { "none" }
        } catch (e: Exception) { "unavailable: " + (e.message ?: "unknown") }
        val active = peer
        val subscriptionState = if (active == null) "no GATT peer" else
            "keyboard=" + (keyboard?.let { subscribed(active, it) } ?: false) +
            ", consumer=" + (consumer?.let { subscribed(active, it) } ?: false) +
            ", bootKeyboard=" + (bootInput?.let { subscribed(active, it) } ?: false)
        val savedBond = try {
            val address = prefs.getString("tv_address", null)
            if (address.isNullOrBlank()) "no saved TV" else bondLabel(a.getRemoteDevice(address).bondState)
        } catch (_: Exception) { "unavailable" }

        return "Device: " + Build.MANUFACTURER + " " + Build.MODEL +
            "\nAndroid API: " + Build.VERSION.SDK_INT +
            "\nBluetooth enabled: " + a.isEnabled +
            "\nBLE feature: " + context.packageManager.hasSystemFeature("android.hardware.bluetooth_le") +
            "\nBLE advertiser: " + adv +
            "\nGATT server: " + (server != null) +
            "\nHID service ready: " + serviceReady +
            "\nAdvertising: " + advertising +
            "\nGATT peer: " + (active?.let { safeName(it) + " / " + it.address } ?: "NONE") +
            "\nGATT connected devices: " + connectedGattPeers +
            "\nSaved TV: " + prefs.getString("tv_name", "none") +
            "\nSaved TV address: " + prefs.getString("tv_address", "none") +
            "\nSaved TV bond state: " + savedBond +
            "\nHID subscriptions: " + subscriptionState +
            "\nLast GATT event: " + lastGattEvent +
            "\nLast GATT status: " + lastGattStatus +
            "\nLast CCCD event: " + lastCccdEvent +
            "\nLast characteristic read: " + lastReadEvent +
            "\nLast characteristic write: " + lastWriteEvent +
            "\nLast notification: " + lastNotificationEvent +
            "\nNotification attempts: " + notificationAttempts +
            "\nNotifications accepted by Android: " + notificationAccepted +
            "\nLast bond / ACL event: " + lastBondEvent +
            "\nPaired devices:\n" + bonded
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
        if (monitorReceiverRegistered) {
            try { context.unregisterReceiver(monitorReceiver) } catch (_: Exception) { }
            monitorReceiverRegistered = false
        }
        try { server?.clearServices() } catch (_: Exception) { }
        try { server?.close() } catch (_: Exception) { }
        server = null
        peer = null
        serviceReady = false
        enabled.clear()
    }

}
