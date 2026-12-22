package com.veya.remote

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

class MainActivity : Activity(), ClassicHidController.Listener {
    private lateinit var controller: ClassicHidController
    private lateinit var status: TextView
    private lateinit var connectButton: Button
    private lateinit var content: LinearLayout
    private lateinit var keyboardInput: EditText
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = ClassicHidController(this, this)
        buildUi()
        requestPermissionsAndStart()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(12))
            setBackgroundColor(Color.rgb(13, 18, 28))
        }
        root.addView(TextView(this).apply {
            text = "VEYA REMOTE"
            textSize = 13f
            letterSpacing = .22f
            setTextColor(Color.rgb(93, 203, 229))
            setTypeface(null, 1)
        })
        root.addView(TextView(this).apply {
            text = "Bluetooth Classic Remote"
            textSize = 25f
            setTextColor(Color.WHITE)
            setPadding(0, dp(3), 0, dp(4))
        })
        status = TextView(this).apply {
            text = "Preparing Bluetooth Classic HID support…"
            textSize = 13f
            maxLines = 8
            setTextIsSelectable(true)
            setTextColor(Color.rgb(190, 204, 220))
            setPadding(0, dp(6), 0, dp(12))
        }
        root.addView(status)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(Color.rgb(27, 37, 52), dp(14))
        }
        card.addView(TextView(this).apply {
            text = "CONNECT YOUR MI TV"
            textSize = 11f
            setTypeface(null, 1)
            setTextColor(Color.rgb(117, 204, 224))
        })
        card.addView(TextView(this).apply {
            text = "1. Pair this phone with your TV in TV Bluetooth settings if it is not already paired.\n" +
                "2. Keep Veya open in the foreground and tap Start / Reconnect.\n" +
                "3. Select MiTV from the paired-device list.\n" +
                "4. Keep Veya open while using the remote."
            textSize = 13f
            setTextColor(Color.rgb(194, 207, 222))
            setPadding(0, dp(8), 0, dp(10))
        })
        connectButton = actionButton("Start / Reconnect") { startOrReconnect() }
        card.addView(connectButton, LinearLayout.LayoutParams(-1, dp(48)))
        card.addView(actionButton("Bluetooth diagnostics (detailed)") {
            val details = controller.diagnostics()
            val diagnosticText = TextView(this).apply {
                text = details
                textSize = 12f
                setTextColor(Color.rgb(220, 230, 240))
                setTextIsSelectable(true)
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            val scroll = ScrollView(this).apply { addView(diagnosticText) }
            android.app.AlertDialog.Builder(this)
                .setTitle("Veya Bluetooth Diagnostics")
                .setView(scroll)
                .setPositiveButton("Close", null)
                .setNeutralButton("Copy") { _, _ ->
                    val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Veya Bluetooth Diagnostics", details))
                    Toast.makeText(this, "Diagnostics copied", Toast.LENGTH_SHORT).show()
                }
                .show()
        }, LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(7) })
        root.addView(card)

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, dp(7))
        }
        listOf("Remote", "Navigation", "Keyboard").forEach { tab ->
            tabs.addView(actionButton(tab) { showTab(tab) },
                LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(5) })
        }
        root.addView(tabs)

        val scroll = ScrollView(this)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        showTab("Remote")
    }

    private fun requestPermissionsAndStart() {
        if (Build.VERSION.SDK_INT >= 31) {
            val missing = arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT
            ).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isNotEmpty()) {
                requestPermissions(missing.toTypedArray(), 410)
                return
            }
        }
        startBluetoothRemote()
    }

    private fun startBluetoothRemote() {
        if (started) return
        val adapter = BluetoothAdapter.getDefaultAdapter()
        if (adapter == null) {
            status.text = "Bluetooth hardware is not available."
            return
        }
        if (!adapter.isEnabled) {
            status.text = "Turn Bluetooth on, then return to Veya Remote."
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), 411)
            } catch (_: Exception) {
                status.text = "Turn on Bluetooth in Android Settings, then tap Start / Reconnect."
            }
            return
        }
        started = true
        controller.start()
    }

    private fun startOrReconnect() {
        if (Build.VERSION.SDK_INT >= 31) {
            val missing = arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE
            ).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isNotEmpty()) {
                requestPermissions(missing.toTypedArray(), 410)
                return
            }
        }
        if (!started) startBluetoothRemote() else controller.reconnect()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 410) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                startBluetoothRemote()
            } else {
                status.text = "Bluetooth Connect permission is required. Allow Nearby devices, then retry."
            }
        }
    }

    @Deprecated("Deprecated by Android API; retained for Android 12")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 411) {
            if (resultCode == RESULT_OK) {
                started = false
                startBluetoothRemote()
            } else status.text = "Bluetooth is still off. Turn it on and retry."
        }
    }

    override fun onStatus(message: String) {
        runOnUiThread { status.text = message }
    }

    override fun onPairedDevicesFound(devices: List<BluetoothDevice>) {
        runOnUiThread {
            val labels = devices.map { device ->
                val name = try { device.name ?: "Bluetooth device" } catch (_: SecurityException) { "Bluetooth device" }
                "$name  •  ${device.address}"
            }.toTypedArray()
            android.app.AlertDialog.Builder(this)
                .setTitle("Select paired TV")
                .setItems(labels) { _, which ->
                    if (which in devices.indices) controller.connectTo(devices[which].address)
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    override fun onConnectionChanged(connected: Boolean, deviceName: String) {
        runOnUiThread {
            if (connected) {
                status.text = "Connected to " + deviceName + " • Bluetooth Classic HID ready."
                connectButton.text = "Connected • Reconnect"
            } else {
                status.text = "TV disconnected from Bluetooth Classic HID. Tap Reconnect."
                connectButton.text = "Reconnect"
            }
        }
    }

    private fun showTab(tab: String) {
        content.removeAllViews()
        when (tab) {
            "Remote" -> {
                addRow("POWER", "MUTE") { send(if (it == 0) "POWER" else "MUTE") }
                addRow("VOL −", "VOL +") { send(if (it == 0) "VOL_DOWN" else "VOL_UP") }
                addDpad()
                addRow("BACK", "HOME") { send(if (it == 0) "BACK" else "HOME") }
                addRow("PLAY / PAUSE", "MENU") { send(if (it == 0) "PLAY_PAUSE" else "MENU") }
            }
            "Navigation" -> {
                content.addView(TextView(this).apply {
                    text = "Navigation Pad"
                    textSize = 20f
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(12), 0, dp(14))
                })
                val pad = TextView(this).apply {
                    text = "Swipe in any direction\n\nTap to select"
                    gravity = Gravity.CENTER
                    textSize = 17f
                    setTextColor(Color.rgb(205, 220, 235))
                    background = rounded(Color.rgb(28, 42, 60), dp(22))
                    setOnTouchListener { _, event ->
                        when (event.action) {
                            MotionEvent.ACTION_DOWN -> {
                                touchDownX = event.x
                                touchDownY = event.y
                                true
                            }
                            MotionEvent.ACTION_UP -> {
                                val dx = event.x - touchDownX
                                val dy = event.y - touchDownY
                                if (abs(dx) < dp(28) && abs(dy) < dp(28)) send("OK")
                                else if (abs(dx) > abs(dy)) send(if (dx > 0) "RIGHT" else "LEFT")
                                else send(if (dy > 0) "DOWN" else "UP")
                                true
                            }
                            else -> true
                        }
                    }
                }
                content.addView(pad, LinearLayout.LayoutParams(-1, dp(245)).apply {
                    leftMargin = dp(10)
                    rightMargin = dp(10)
                    bottomMargin = dp(12)
                })
                addRow("BACK", "HOME") { send(if (it == 0) "BACK" else "HOME") }
            }
            else -> {
                content.addView(TextView(this).apply {
                    text = "Type in the active TV text field"
                    textSize = 15f
                    setTextColor(Color.rgb(194, 207, 222))
                    setPadding(0, dp(18), 0, dp(12))
                })
                keyboardInput = EditText(this).apply {
                    hint = "Type in English"
                    textSize = 17f
                    minLines = 3
                    gravity = Gravity.TOP
                    setTextColor(Color.WHITE)
                    setHintTextColor(Color.GRAY)
                    background = rounded(Color.rgb(27, 37, 52), dp(12))
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    imeOptions = EditorInfo.IME_ACTION_SEND
                }
                content.addView(keyboardInput, LinearLayout.LayoutParams(-1, dp(120)).apply {
                    leftMargin = dp(8)
                    rightMargin = dp(8)
                })
                content.addView(actionButton("SEND TEXT TO TV") {
                    controller.sendText(keyboardInput.text.toString())
                }, LinearLayout.LayoutParams(-1, dp(50)).apply {
                    leftMargin = dp(8)
                    rightMargin = dp(8)
                    topMargin = dp(10)
                })
                content.addView(TextView(this).apply {
                    text = "Standard Bluetooth keyboard input. Keep a TV text field focused. This test build supports basic English / US keyboard characters."
                    textSize = 12f
                    setTextColor(Color.GRAY)
                    setPadding(dp(8), dp(12), dp(8), 0)
                })
            }
        }
    }

    private var touchDownX = 0f
    private var touchDownY = 0f

    private fun send(command: String) = controller.sendCommand(command)

    private fun addDpad() {
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        fun line(vararg labels: String) {
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
            labels.forEach { label ->
                row.addView(actionButton(label) {
                    send(when (label) {
                        "↑" -> "UP"
                        "↓" -> "DOWN"
                        "←" -> "LEFT"
                        "→" -> "RIGHT"
                        else -> "OK"
                    })
                }, LinearLayout.LayoutParams(dp(66), dp(58)).apply {
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                })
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
            row.addView(actionButton(label) { action(index) },
                LinearLayout.LayoutParams(0, dp(54), 1f).apply {
                    setMargins(dp(4), dp(5), dp(4), dp(5))
                })
        }
        content.addView(row, LinearLayout.LayoutParams(-1, dp(64)))
    }

    private fun actionButton(label: String, action: () -> Unit) =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.WHITE)
            minHeight = dp(42)
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(38, 57, 79))
            setOnClickListener { action() }
        }

    private fun rounded(color: Int, radius: Int) =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius.toFloat()
        }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onResume() {
        super.onResume()
        if (started) controller.ensureRegistered()
    }

    override fun onDestroy() {
        controller.close()
        super.onDestroy()
    }
}
