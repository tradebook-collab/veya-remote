package com.veya.remote

import android.Manifest
import android.app.Activity
import android.bluetooth.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.*
import android.view.ViewGroup

class MainActivity : Activity() {
    private var hid: BluetoothHidDevice? = null
    private var tv: BluetoothDevice? = null
    private lateinit var status: TextView
    private lateinit var panel: LinearLayout
    private val bt: BluetoothAdapter? get() = BluetoothAdapter.getDefaultAdapter()

    private val reportDescriptor = byteArrayOf(
        0x05,0x01,0x09,0x06,0xA1.toByte(),0x01,0x85.toByte(),0x01,
        0x05,0x07,0x19,0xE0.toByte(),0x29,0xE7.toByte(),0x15,0x00,0x25,0x01,
        0x75,0x01,0x95.toByte(),0x08,0x81.toByte(),0x02,0x95.toByte(),0x01,0x75,0x08,0x81.toByte(),0x01,
        0x95.toByte(),0x06,0x75,0x08,0x15,0x00,0x25,0x65,0x05,0x07,0x19,0x00,0x29,0x65,0x81.toByte(),0x00,0xC0.toByte(),
        0x05,0x0C,0x09,0x01,0xA1.toByte(),0x01,0x85.toByte(),0x02,0x15,0x00,0x26,0xFF.toByte(),0x03,
        0x19,0x00,0x2A,0xFF.toByte(),0x03,0x75,0x10,0x95.toByte(),0x01,0x81.toByte(),0x00,0xC0.toByte()
    )

    private val hidCallback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(device: BluetoothDevice?, registered: Boolean) {
            runOnUiThread { status.text = if (registered) "HID ready — pair from your TV Bluetooth settings" else "Bluetooth HID registration failed" }
        }
        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            runOnUiThread {
                if (state == BluetoothProfile.STATE_CONNECTED) tv = device
                if (state == BluetoothProfile.STATE_DISCONNECTED && tv == device) tv = null
                status.text = when (state) {
                    BluetoothProfile.STATE_CONNECTED -> "Connected: ${device?.name ?: "TV"}"
                    BluetoothProfile.STATE_CONNECTING -> "Connecting…"
                    BluetoothProfile.STATE_DISCONNECTED -> "Not connected — pair from TV settings"
                    else -> "Bluetooth status: $state"
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 24, 18, 12)
            setBackgroundColor(0xFF101318.toInt())
        }
        root.addView(TextView(this).apply {
            text = "Veya Remote"; textSize = 26f; setTextColor(0xFFFFFFFF.toInt())
        })
        status = TextView(this).apply {
            text = "Bluetooth not prepared"; textSize = 13f
            setTextColor(0xFFB8C2D1.toInt()); setPadding(0, 10, 0, 18)
        }
        root.addView(status)
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Remote", "Navigation", "Keyboard").forEachIndexed { index, label ->
            tabs.addView(button(label) { showTab(index) }, LinearLayout.LayoutParams(0, 52, 1f))
        }
        root.addView(tabs)
        panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        root.addView(panel, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        showTab(0)
        requestBluetoothPermissionIfNeeded()
    }

    private fun requestBluetoothPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 9)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 9) {
            status.text = if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                "Nearby devices permission granted — tap Prepare Bluetooth connection"
            } else {
                "Nearby devices permission is required for Bluetooth remote control"
            }
        }
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; setOnClickListener { action() }
    }

    private fun row(vararg labels: String, action: (Int) -> Unit) {
        val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        labels.forEachIndexed { i, label -> line.addView(button(label) { action(i) }, LinearLayout.LayoutParams(0, 58, 1f)) }
        panel.addView(line)
    }

    private fun showTab(tab: Int) {
        panel.removeAllViews()
        when (tab) {
            0 -> {
                row("Power", "Mute") { if (it == 0) sendConsumer(0x0030) else sendConsumer(0x00E2) }
                row("Vol −", "Vol +") { sendConsumer(if (it == 0) 0x00EA else 0x00E9) }
                row("◀", "▲", "OK", "▼", "▶") {
                    sendKey(when (it) { 0 -> 0x50; 1 -> 0x52; 2 -> 0x28; 3 -> 0x51; else -> 0x4F })
                }
                row("Back", "Home") { sendKey(if (it == 0) 0x29 else 0x4A) }
                panel.addView(button("Prepare Bluetooth connection") { prepareBluetooth() })
            }
            1 -> {
                panel.addView(TextView(this).apply {
                    text = "Navigation controls"; textSize = 19f; gravity = Gravity.CENTER
                    setTextColor(0xFFFFFFFF.toInt()); setPadding(0, 20, 0, 20)
                })
                row("←", "↑", "OK", "↓", "→") {
                    sendKey(when (it) { 0 -> 0x50; 1 -> 0x52; 2 -> 0x28; 3 -> 0x51; else -> 0x4F })
                }
                panel.addView(TextView(this).apply {
                    text = "True touchpad gestures need a TV-specific Wi-Fi protocol."; setTextColor(0xFFB8C2D1.toInt())
                })
            }
            else -> {
                val field = EditText(this).apply { hint = "Type text for TV"; setTextColor(0xFFFFFFFF.toInt()) }
                panel.addView(field, LinearLayout.LayoutParams(-1, 58))
                panel.addView(button("Send text") { field.text.toString().forEach { sendCharacter(it) } })
                panel.addView(button("Open phone keyboard") {
                    field.requestFocus()
                    (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
                })
            }
        }
    }

    private fun prepareBluetooth() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            requestBluetoothPermissionIfNeeded()
            status.text = "Allow Nearby devices permission, then tap Prepare again"
            return
        }
        val adapter = bt
        if (adapter == null) { status.text = "Bluetooth is not available on this phone"; return }
        if (!adapter.isEnabled) {
            status.text = "Turn Bluetooth on, then tap Prepare again"
            startActivity(android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
            return
        }
        try {
            adapter.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    if (profile != BluetoothProfile.HID_DEVICE) return
                    hid = proxy as BluetoothHidDevice
                    val sdp = BluetoothHidDeviceAppSdpSettings("Veya Remote", "Bluetooth TV Remote", "Veya", BluetoothHidDevice.SUBCLASS1_COMBO, reportDescriptor)
                    val accepted = hid?.registerApp(sdp, null, null, mainExecutor, hidCallback) ?: false
                    runOnUiThread { status.text = if (accepted) "Starting Bluetooth HID… Now pair from TV settings" else "Phone does not allow HID registration" }
                }
                override fun onServiceDisconnected(profile: Int) { hid = null; tv = null }
            }, BluetoothProfile.HID_DEVICE)
        } catch (e: SecurityException) {
            status.text = "Allow Nearby devices permission and retry"
        } catch (e: Exception) {
            status.text = "Bluetooth HID unavailable: ${e.message}"
        }
    }

    private fun sendKey(usage: Int) {
        val device = tv ?: run { toast("Pair this phone with the TV first"); return }
        try {
            hid?.sendReport(device, 1, byteArrayOf(0, 0, usage.toByte(), 0, 0, 0, 0, 0))
            hid?.sendReport(device, 1, ByteArray(8))
        } catch (_: Exception) { toast("Could not send key") }
    }

    private fun sendConsumer(usage: Int) {
        val device = tv ?: run { toast("Pair this phone with the TV first"); return }
        try {
            hid?.sendReport(device, 2, byteArrayOf(usage.toByte(), (usage shr 8).toByte()))
            hid?.sendReport(device, 2, byteArrayOf(0, 0))
        } catch (_: Exception) { toast("TV may not support this button") }
    }

    private fun sendCharacter(char: Char) {
        val c = char.lowercaseChar()
        val code = when (c) {
            in 'a'..'z' -> 0x04 + (c.code - 'a'.code)
            in '1'..'9' -> 0x1E + (c.code - '1'.code)
            '0' -> 0x27
            ' ' -> 0x2C
            '\n' -> 0x28
            else -> return
        }
        val device = tv ?: run { toast("Pair this phone with the TV first"); return }
        val modifier = if (char.isUpperCase()) 0x02 else 0
        hid?.sendReport(device, 1, byteArrayOf(modifier.toByte(), 0, code.toByte(), 0, 0, 0, 0, 0))
        hid?.sendReport(device, 1, ByteArray(8))
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        try { hid?.unregisterApp() } catch (_: Exception) { }
        try { if (hid != null) bt?.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid) } catch (_: Exception) { }
        super.onDestroy()
    }
}
