package com.veya.remote

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.*
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.math.abs

class MainActivity : Activity() {
    companion object {
        private val SERVICE_UUID: UUID = UUID.fromString("b37a72b0-7e14-4a4f-9b54-564559415241")
    }

    private val adapter: BluetoothAdapter? get() = BluetoothAdapter.getDefaultAdapter()
    private val found = LinkedHashMap<String, BluetoothDevice>()
    @Volatile private var selectedDevice: BluetoothDevice? = null
    @Volatile private var socket: BluetoothSocket? = null
    private var reader: BufferedReader? = null
    private var writer: OutputStreamWriter? = null
    private var receiverRegistered = false
    private lateinit var status: TextView
    private lateinit var pinInput: EditText
    private lateinit var deviceList: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var scanButton: Button
    private lateinit var connectButton: Button
    private lateinit var reconnectButton: Button
    private lateinit var forgetButton: Button
    private lateinit var pairingCard: LinearLayout
    private lateinit var closePairingButton: Button
    private lateinit var collapsedConnectionBar: LinearLayout
    private lateinit var collapsedConnectionText: TextView
    private lateinit var keyboardInput: EditText

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device = if (Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    if (device != null) addDevice(device)
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> runOnUiThread {
                    scanButton.isEnabled = true
                    scanButton.text = "Scan again"
                    if (found.isEmpty()) status.text = "No Bluetooth device found. Keep Veya TV open and discoverable."
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        registerReceiver(bluetoothReceiver, filter)
        receiverRegistered = true
        requestBluetoothPermissions()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(12))
            setBackgroundColor(Color.rgb(13, 18, 28))
        }
        root.addView(TextView(this).apply {
            text = "VEYA"; textSize = 13f; letterSpacing = .25f
            setTextColor(Color.rgb(88, 207, 231)); setTypeface(null, 1)
        })
        root.addView(TextView(this).apply {
            text = "Remote"; textSize = 27f; setTextColor(Color.WHITE); setPadding(0, 0, 0, dp(2))
        })
        status = TextView(this).apply {
            text = "Bluetooth: not connected"; textSize = 13f
            setTextColor(Color.rgb(175, 190, 208)); setPadding(0, dp(5), 0, dp(12))
        }
        root.addView(status)

        pairingCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(Color.rgb(27, 37, 52), dp(14))
        }
        val pairingHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        pairingHeader.addView(TextView(this).apply {
            text = "PAIR WITH YOUR TV"; textSize = 11f; setTypeface(null, 1)
            setTextColor(Color.rgb(117, 204, 224))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        closePairingButton = actionButton("Close") { collapsePairingPanel() }.apply {
            visibility = View.GONE
            textSize = 12f
            contentDescription = "Close Bluetooth search and pairing panel"
        }
        pairingHeader.addView(closePairingButton, LinearLayout.LayoutParams(dp(72), dp(34)))
        pairingCard.addView(pairingHeader)
        val codeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        pinInput = EditText(this).apply {
            hint = "6-digit TV code"; textSize = 16f; setSingleLine(true)
            setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setPadding(dp(10), 0, dp(10), 0)
            background = rounded(Color.rgb(16, 24, 37), dp(9))
        }
        codeRow.addView(pinInput, LinearLayout.LayoutParams(0, dp(48), 1f))
        connectButton = actionButton("Connect") { connectSelectedDevice() }
        codeRow.addView(connectButton, LinearLayout.LayoutParams(dp(108), dp(48)).apply { leftMargin = dp(8) })
        pairingCard.addView(codeRow)
        scanButton = actionButton("Find TV") { startScan() }
        pairingCard.addView(scanButton, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(8) })

        val savedActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        reconnectButton = actionButton("Reconnect saved TV") { reconnectSavedTv() }
        forgetButton = actionButton("Forget") { forgetSavedTv() }
        val savedTvAvailable = hasSavedTv()
        reconnectButton.visibility = if (savedTvAvailable) View.VISIBLE else View.GONE
        forgetButton.visibility = if (savedTvAvailable) View.VISIBLE else View.GONE
        savedActions.addView(reconnectButton, LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(6) })
        savedActions.addView(forgetButton, LinearLayout.LayoutParams(dp(82), dp(42)))
        pairingCard.addView(savedActions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })

        deviceList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pairingCard.addView(deviceList)
        root.addView(pairingCard)

        collapsedConnectionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(5), dp(6), dp(5))
            background = rounded(Color.rgb(27, 37, 52), dp(12))
            visibility = View.GONE
        }
        collapsedConnectionText = TextView(this).apply {
            text = "Connected to TV"
            textSize = 13f
            setTextColor(Color.rgb(113, 220, 157))
        }
        collapsedConnectionBar.addView(
            collapsedConnectionText,
            LinearLayout.LayoutParams(0, dp(38), 1f)
        )
        collapsedConnectionBar.addView(
            actionButton("Show") { expandPairingPanel() },
            LinearLayout.LayoutParams(dp(76), dp(38))
        )
        root.addView(
            collapsedConnectionBar,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) }
        )

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, dp(8))
        }
        listOf("Remote", "Navigation", "Keyboard").forEach { label ->
            val tab = actionButton(label) { showTab(label) }
            tabs.addView(tab, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(5) })
        }
        root.addView(tabs)

        val scroll = ScrollView(this)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        showTab("Remote")
    }

    private fun showTab(tab: String) {
        content.removeAllViews()
        when (tab) {
            "Remote" -> {
                addRow("POWER MENU", "MUTE") { send(if (it == 0) "POWER_MENU" else "MUTE") }
                addRow("VOL −", "VOL +") { send(if (it == 0) "VOL_DOWN" else "VOL_UP") }
                addDpad()
                addRow("BACK", "HOME") { send(if (it == 0) "BACK" else "HOME") }
            }
            "Navigation" -> {
                content.addView(TextView(this).apply {
                    text = "Navigation Pad"; textSize = 20f; setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(14))
                })
                val pad = TextView(this).apply {
                    text = "Swipe in any direction\n\nTap to select"
                    gravity = Gravity.CENTER; textSize = 17f
                    setTextColor(Color.rgb(205, 220, 235))
                    background = rounded(Color.rgb(28, 42, 60), dp(22))
                    setOnTouchListener(object : View.OnTouchListener {
                        var downX = 0f; var downY = 0f
                        override fun onTouch(v: View, e: MotionEvent): Boolean {
                            when (e.action) {
                                MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; return true }
                                MotionEvent.ACTION_UP -> {
                                    val dx = e.x - downX
                                    val dy = e.y - downY
                                    if (abs(dx) < dp(28) && abs(dy) < dp(28)) send("OK")
                                    else if (abs(dx) > abs(dy)) send(if (dx > 0) "RIGHT" else "LEFT")
                                    else send(if (dy > 0) "DOWN" else "UP")
                                    return true
                                }
                            }
                            return true
                        }
                    })
                }
                content.addView(pad, LinearLayout.LayoutParams(-1, dp(245)).apply {
                    leftMargin = dp(10); rightMargin = dp(10); bottomMargin = dp(12)
                })
                addRow("BACK", "HOME") { send(if (it == 0) "BACK" else "HOME") }
            }
            else -> {
                content.addView(TextView(this).apply {
                    text = "Send text to the active TV text field"; textSize = 15f
                    setTextColor(Color.rgb(194, 207, 222)); setPadding(0, dp(18), 0, dp(12))
                })
                keyboardInput = EditText(this).apply {
                    hint = "Type here"; textSize = 17f; minLines = 3; gravity = Gravity.TOP
                    setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
                    background = rounded(Color.rgb(27, 37, 52), dp(12)); setPadding(dp(12), dp(12), dp(12), dp(12))
                }
                content.addView(keyboardInput, LinearLayout.LayoutParams(-1, dp(120)).apply {
                    leftMargin = dp(8); rightMargin = dp(8)
                })
                content.addView(actionButton("SEND TEXT TO TV") {
                    val bytes = Base64.encodeToString(keyboardInput.text.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                    send("TEXT|$bytes")
                }, LinearLayout.LayoutParams(-1, dp(50)).apply {
                    leftMargin = dp(8); rightMargin = dp(8); topMargin = dp(10)
                })
                content.addView(TextView(this).apply {
                    text = "The TV must have a text-entry field focused. Some apps do not allow external text insertion."
                    textSize = 12f; setTextColor(Color.GRAY); setPadding(dp(8), dp(12), dp(8), 0)
                })
            }
        }
    }

    private fun addDpad() {
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        fun line(vararg cells: String) {
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
            cells.forEach { label ->
                val b = actionButton(label) { send(when (label) {
                    "↑" -> "UP"; "↓" -> "DOWN"; "←" -> "LEFT"; "→" -> "RIGHT"; else -> "OK"
                }) }
                row.addView(b, LinearLayout.LayoutParams(dp(66), dp(58)).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
            grid.addView(row)
        }
        line("", "↑", "")
        line("←", "OK", "→")
        line("", "↓", "")
        content.addView(grid)
    }

    private fun addRow(left: String, right: String, action: (Int) -> Unit) {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
        listOf(left, right).forEachIndexed { index, label ->
            row.addView(actionButton(label) { action(index) }, LinearLayout.LayoutParams(0, dp(54), 1f).apply {
                setMargins(dp(4), dp(5), dp(4), dp(5))
            })
        }
        content.addView(row, LinearLayout.LayoutParams(-1, dp(64)))
    }

    private fun requestBluetoothPermissions() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.BLUETOOTH_SCAN)
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (needed.isNotEmpty()) requestPermissions(needed.toTypedArray(), 100)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100) {
            status.text = if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                "Bluetooth permission ready. Find your TV."
            } else "Bluetooth permission was denied. Allow it in App settings."
        }
    }

    private fun startScan() {
        val a = adapter
        if (a == null) { status.text = "This phone does not have Bluetooth."; return }
        if (!hasBluetoothPermission()) { requestBluetoothPermissions(); return }
        if (!a.isEnabled) {
            status.text = "Turn on Bluetooth to find your TV."
            startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), 101)
            return
        }
        try {
            if (a.isDiscovering) a.cancelDiscovery()
            found.clear()
            deviceList.removeAllViews()
            for (device in a.bondedDevices) addDevice(device)
            scanButton.isEnabled = false
            scanButton.text = "Searching…"
            status.text = "Searching for Bluetooth devices. Keep Veya TV open."
            a.startDiscovery()
        } catch (e: SecurityException) {
            status.text = "Bluetooth permission required: allow Nearby devices."
        } catch (e: Exception) {
            status.text = "Could not start Bluetooth scan: " + (e.message ?: "unknown error")
        }
    }

    private fun hasBluetoothPermission(): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
             checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)

    private fun addDevice(device: BluetoothDevice) {
        try {
            val key = device.address ?: return
            if (found.containsKey(key)) return
            found[key] = device
            runOnUiThread {
                val name = try { device.name ?: "Bluetooth device" } catch (_: SecurityException) { "Bluetooth device" }
                val item = actionButton(name + "  •  " + key.takeLast(5)) {
                    selectedDevice = device
                    status.text = "Selected " + name + ". Enter the code shown on TV, then tap Connect."
                }
                item.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                deviceList.addView(item, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(3) })
            }
        } catch (_: SecurityException) { }
    }

    private fun connectSelectedDevice() {
        val device = selectedDevice ?: run {
            status.text = "First tap Find TV and select your TV from the device list."
            return
        }
        val pin = pinInput.text.toString().trim()
        if (pin.length != 6 || pin.any { !it.isDigit() }) {
            pinInput.error = "Enter the 6-digit code shown on TV"
            return
        }
        connectToDevice(device, pin, null, false)
    }

    private fun reconnectSavedTv() {
        val prefs = getSharedPreferences("veya_remote_pairing", MODE_PRIVATE)
        val address = prefs.getString("saved_tv_address", null)
        val token = prefs.getString("saved_tv_token", null)
        if (address.isNullOrBlank() || token.isNullOrBlank()) {
            status.text = "No saved TV. Find your TV and pair with its code first."
            return
        }
        val a = adapter
        if (a == null) {
            status.text = "This phone does not have Bluetooth."
            return
        }
        if (!hasBluetoothPermission()) {
            requestBluetoothPermissions()
            return
        }
        try {
            if (!a.isEnabled) {
                status.text = "Turn on Bluetooth, then tap Reconnect saved TV."
                startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), 101)
                return
            }
            val device = a.getRemoteDevice(address)
            selectedDevice = device
            connectToDevice(device, null, token, true)
        } catch (e: Exception) {
            status.text = "Could not open saved TV: " + (e.message ?: "Bluetooth error")
        }
    }

    private fun connectToDevice(
        device: BluetoothDevice,
        pin: String?,
        resumeToken: String?,
        isResume: Boolean
    ) {
        val a = adapter ?: return
        if (!hasBluetoothPermission()) {
            requestBluetoothPermissions()
            return
        }
        try { if (a.isDiscovering) a.cancelDiscovery() } catch (_: Exception) { }

        connectButton.isEnabled = false
        reconnectButton.isEnabled = false
        status.text = if (isResume) "Reconnecting to " + safeName(device) + "…" else "Connecting to " + safeName(device) + "…"

        thread(name = "VeyaBluetoothConnect") {
            var candidate: BluetoothSocket? = null
            try {
                candidate = device.createInsecureRfcommSocketToServiceRecord(SERVICE_UUID)
                candidate.connect()
                val out = OutputStreamWriter(candidate.outputStream, Charsets.UTF_8)
                val input = BufferedReader(InputStreamReader(candidate.inputStream, Charsets.UTF_8))
                val request = if (isResume) "RESUME|$resumeToken\n" else "PAIR|$pin\n"
                out.write(request)
                out.flush()

                val response = input.readLine() ?: throw IllegalStateException("TV closed the connection.")
                val responseParts = response.split("|")
                if (responseParts.firstOrNull() != "OK") {
                    val message = when (response) {
                        "NO|CODE" -> "Code incorrect. Check the number shown on TV."
                        "NO|REPAIR_REQUIRED" -> "Saved pairing was reset on TV. Find TV and pair again with the displayed code."
                        else -> "TV did not accept pairing: " + response
                    }
                    throw IllegalStateException(message)
                }

                val savedToken = responseParts.getOrNull(2)
                    ?: throw IllegalStateException("TV app is older than the phone app. Update Veya TV first.")
                if (savedToken.length < 32) throw IllegalStateException("TV returned an invalid secure pairing token.")

                val ready = responseParts.getOrNull(3) == "READY"
                val connectedSocket = candidate ?: throw IllegalStateException("Bluetooth socket was not created.")
                socket = connectedSocket
                writer = out
                reader = input

                getSharedPreferences("veya_remote_pairing", MODE_PRIVATE).edit()
                    .putString("saved_tv_address", device.address)
                    .putString("saved_tv_token", savedToken)
                    .putString("saved_tv_name", safeName(device))
                    .apply()

                runOnUiThread {
                    val deviceName = safeName(device)
                    status.text = if (ready) {
                        "Connected to " + deviceName + " • remote ready"
                    } else {
                        "Connected to " + deviceName + " • enable Accessibility on TV"
                    }
                    connectButton.isEnabled = true
                    connectButton.text = "Connected"
                    reconnectButton.isEnabled = true
                    reconnectButton.visibility = View.VISIBLE
                    forgetButton.visibility = View.VISIBLE
                    closePairingButton.visibility = View.VISIBLE
                    collapsedConnectionText.text = if (ready) "Connected • " + deviceName else "Connected • TV controls need Accessibility"
                    if (isResume) collapsePairingPanel()
                }

                thread(name = "VeyaReadResponses") {
                    try {
                        while (true) {
                            val reply = input.readLine() ?: break
                            if (reply.startsWith("ACK|")) {
                                val result = reply.removePrefix("ACK|")
                                runOnUiThread {
                                    status.text = when (result) {
                                        "ACCESSIBILITY_NOT_ENABLED" -> "Connected, but TV Accessibility service is not running."
                                        "NO_ACTIVE_WINDOW" -> "Connected • TV has no active accessibility window."
                                        else -> "Connected • " + result
                                    }
                                }
                            }
                        }
                    } catch (_: Exception) {
                        // Process the remote socket close below.
                    }
                    if (socket === connectedSocket) {
                        closeConnection()
                        runOnUiThread {
                            status.text = "TV connection lost. Tap Reconnect saved TV."
                            connectButton.text = "Connect"
                            reconnectButton.isEnabled = true
                            closePairingButton.visibility = View.GONE
                            pairingCard.visibility = View.VISIBLE
                            collapsedConnectionBar.visibility = View.GONE
                        }
                    }
                }
            } catch (e: Exception) {
                try { candidate?.close() } catch (_: Exception) { }
                runOnUiThread {
                    status.text = "Connection failed: " + (e.message ?: "Bluetooth error")
                    connectButton.isEnabled = true
                    connectButton.text = "Connect"
                    reconnectButton.isEnabled = true
                }
            }
        }
    }

    private fun hasSavedTv(): Boolean {
        val prefs = getSharedPreferences("veya_remote_pairing", MODE_PRIVATE)
        return !prefs.getString("saved_tv_address", null).isNullOrBlank() &&
            !prefs.getString("saved_tv_token", null).isNullOrBlank()
    }

    private fun forgetSavedTv() {
        getSharedPreferences("veya_remote_pairing", MODE_PRIVATE).edit().clear().apply()
        closeConnection()
        reconnectButton.visibility = View.GONE
        forgetButton.visibility = View.GONE
        closePairingButton.visibility = View.GONE
        pairingCard.visibility = View.VISIBLE
        collapsedConnectionBar.visibility = View.GONE
        connectButton.text = "Connect"
        connectButton.isEnabled = true
        status.text = "Saved TV forgotten. Find TV and pair again."
    }

    private fun safeName(device: BluetoothDevice): String =
        try { device.name ?: "TV" } catch (_: SecurityException) { "TV" }

    private fun send(command: String) {
        val out = writer
        if (socket == null || out == null || socket?.isConnected != true) {
            status.text = "Not connected. Find your TV and pair first."
            return
        }
        thread(name = "VeyaSendCommand") {
            try {
                synchronized(out) { out.write("$command\n"); out.flush() }
                runOnUiThread { status.text = "Connected • sent " + command.substringBefore('|') }
            } catch (_: Exception) {
                closeConnection()
                runOnUiThread {
                    status.text = "TV connection lost. Tap Reconnect saved TV."
                    connectButton.text = "Connect"
                    reconnectButton.isEnabled = true
                    closePairingButton.visibility = View.GONE
                    pairingCard.visibility = View.VISIBLE
                    collapsedConnectionBar.visibility = View.GONE
                }
            }
        }
    }

    private fun collapsePairingPanel() {
        if (socket?.isConnected != true) {
            status.text = "Connect to your TV before closing the pairing panel."
            return
        }
        pairingCard.visibility = View.GONE
        collapsedConnectionBar.visibility = View.VISIBLE
    }

    private fun expandPairingPanel() {
        pairingCard.visibility = View.VISIBLE
        collapsedConnectionBar.visibility = View.GONE
    }

    private fun closeConnection() {
        try { socket?.close() } catch (_: Exception) { }
        socket = null; reader = null; writer = null
    }

    private fun actionButton(label: String, action: () -> Unit): Button = Button(this).apply {
        text = label; isAllCaps = false; textSize = 13f
        setTextColor(Color.WHITE)
        backgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(38, 57, 79))
        setOnClickListener { action() }
    }

    private fun rounded(color: Int, radius: Int) = android.graphics.drawable.GradientDrawable().apply {
        setColor(color); cornerRadius = radius.toFloat()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        try { adapter?.cancelDiscovery() } catch (_: Exception) { }
        if (receiverRegistered) try { unregisterReceiver(bluetoothReceiver) } catch (_: Exception) { }
        closeConnection()
        super.onDestroy()
    }
}
