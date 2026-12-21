package com.veya.remote

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.*
import kotlin.math.abs

class MainActivity : Activity(), BluetoothHidController.Listener {
    private lateinit var controller: BluetoothHidController
    private lateinit var status: TextView
    private lateinit var pairingCard: LinearLayout
    private lateinit var discoverButton: Button
    private lateinit var reconnectButton: Button
    private lateinit var forgetButton: Button
    private lateinit var closePairingButton: Button
    private lateinit var collapsedBar: LinearLayout
    private lateinit var collapsedText: TextView
    private lateinit var content: LinearLayout
    private lateinit var keyboardInput: EditText
    private var hidStarted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = BluetoothHidController(this, this)
        buildUi()
        requestHidPermissionsAndStart()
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
            text = "Preparing Bluetooth HID…"; textSize = 13f
            maxLines = 12
            setTextIsSelectable(true)
            setTextColor(Color.rgb(175, 190, 208)); setPadding(0, dp(5), 0, dp(12))
        }
        root.addView(status)

        pairingCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(Color.rgb(27, 37, 52), dp(14))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = "PAIR WITH YOUR MI TV"; textSize = 11f; setTypeface(null, 1)
            setTextColor(Color.rgb(117, 204, 224))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        closePairingButton = actionButton("Close") { collapsePairingPanel() }.apply {
            visibility = View.GONE
            textSize = 12f
        }
        header.addView(closePairingButton, LinearLayout.LayoutParams(dp(72), dp(34)))
        pairingCard.addView(header)

        pairingCard.addView(TextView(this).apply {
            text = "1. Tap Make discoverable below.\n2. On your Mi TV, open Settings → Remotes & Accessories → Add accessory.\n3. Select your phone (it may appear as POCO M3) and confirm pairing."
            textSize = 13f
            setTextColor(Color.rgb(194, 207, 222))
            setPadding(0, dp(8), 0, dp(10))
        })

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        discoverButton = actionButton("Make discoverable") { makeDiscoverable() }
        buttons.addView(discoverButton, LinearLayout.LayoutParams(0, dp(46), 1f).apply { rightMargin = dp(6) })
        reconnectButton = actionButton("Reconnect") { controller.reconnectSavedHost() }
        buttons.addView(reconnectButton, LinearLayout.LayoutParams(0, dp(46), 1f))
        pairingCard.addView(buttons)

        pairingCard.addView(
            actionButton("Check Bluetooth status") {
                status.text = controller.diagnoseBluetooth()
            },
            LinearLayout.LayoutParams(-1, dp(38)).apply { topMargin = dp(7) }
        )

        forgetButton = actionButton("Forget saved TV") { controller.forgetSavedHost() }.apply {
            visibility = View.GONE
        }
        pairingCard.addView(forgetButton, LinearLayout.LayoutParams(-1, dp(38)).apply { topMargin = dp(6) })
        root.addView(pairingCard)

        collapsedBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(5), dp(6), dp(5))
            background = rounded(Color.rgb(27, 37, 52), dp(12))
            visibility = View.GONE
        }
        collapsedText = TextView(this).apply {
            text = "Connected to TV"; textSize = 13f
            setTextColor(Color.rgb(113, 220, 157))
        }
        collapsedBar.addView(collapsedText, LinearLayout.LayoutParams(0, dp(38), 1f))
        collapsedBar.addView(actionButton("Show") { expandPairingPanel() },
            LinearLayout.LayoutParams(dp(76), dp(38)))
        root.addView(collapsedBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, dp(8))
        }
        listOf("Remote", "Navigation", "Keyboard").forEach { label ->
            tabs.addView(actionButton(label) { showTab(label) },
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

    private fun requestHidPermissionsAndStart() {
        if (Build.VERSION.SDK_INT >= 31) {
            val missing = arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE
            ).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isNotEmpty()) {
                requestPermissions(missing.toTypedArray(), 100)
                return
            }
        }
        startHid()
    }

    private fun startHid() {
        if (hidStarted) return
        val adapter = android.bluetooth.BluetoothAdapter.getDefaultAdapter()
        if (adapter == null) {
            status.text = "This phone does not have Bluetooth hardware."
            return
        }
        if (!adapter.isEnabled) {
            status.text = "Turn on Bluetooth, then return to Veya Remote."
            try {
                startActivityForResult(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE), 101)
            } catch (_: Exception) {
                status.text = "Turn on Bluetooth in phone Settings, then tap Start HID."
            }
            return
        }
        hidStarted = true
        controller.start()
    }

    private fun makeDiscoverable() {
        if (!hidStarted) {
            requestHidPermissionsAndStart()
            status.text = "Starting HID profile. Tap Make discoverable again when ready."
            return
        }
        controller.makeDiscoverable(this)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                startHid()
            } else {
                status.text = "Nearby devices permission is required for Bluetooth HID. Allow it in App settings."
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 101) {
            if (resultCode == RESULT_OK) {
                hidStarted = false
                startHid()
            } else {
                status.text = "Bluetooth is still off. Turn it on and try again."
            }
        } else if (requestCode == BluetoothHidController.REQUEST_DISCOVERABLE) {
            status.text = if (resultCode > 0) {
                "Phone is discoverable. On the TV, open Bluetooth settings and choose Add accessory."
            } else {
                "Discoverability was not allowed. Use phone Bluetooth settings to make the phone visible."
            }
        }
    }

    override fun onStatus(message: String) {
        if (::status.isInitialized) status.text = message
    }

    override fun onRegistered(registered: Boolean) {
        if (::status.isInitialized && !registered) {
            reconnectButton.isEnabled = false
        } else if (::reconnectButton.isInitialized) {
            reconnectButton.isEnabled = true
        }
    }

    override fun onConnectionChanged(connected: Boolean, hostName: String) {
        runOnUiThread {
            if (connected) {
                val name = hostName.ifBlank { "Mi TV" }
                collapsedText.text = "Connected • $name"
                forgetButton.visibility = View.VISIBLE
                closePairingButton.visibility = View.VISIBLE
                reconnectButton.isEnabled = true
            } else {
                closePairingButton.visibility = View.GONE
                pairingCard.visibility = View.VISIBLE
                collapsedBar.visibility = View.GONE
            }
        }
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
                        var downX = 0f
                        var downY = 0f
                        override fun onTouch(v: View, e: MotionEvent): Boolean {
                            when (e.action) {
                                MotionEvent.ACTION_DOWN -> {
                                    downX = e.x
                                    downY = e.y
                                    return true
                                }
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
                    background = rounded(Color.rgb(27, 37, 52), dp(12))
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    imeOptions = EditorInfo.IME_ACTION_SEND
                }
                content.addView(keyboardInput, LinearLayout.LayoutParams(-1, dp(120)).apply {
                    leftMargin = dp(8); rightMargin = dp(8)
                })
                content.addView(actionButton("SEND TEXT TO TV") {
                    controller.sendText(keyboardInput.text.toString())
                }, LinearLayout.LayoutParams(-1, dp(50)).apply {
                    leftMargin = dp(8); rightMargin = dp(8); topMargin = dp(10)
                })
                content.addView(TextView(this).apply {
                    text = "Text is sent as standard Bluetooth keyboard input. Keep the TV text field focused."
                    textSize = 12f; setTextColor(Color.GRAY); setPadding(dp(8), dp(12), dp(8), 0)
                })
            }
        }
    }

    private fun send(command: String) = controller.sendCommand(command)

    private fun addDpad() {
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        fun line(vararg cells: String) {
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
            cells.forEach { label ->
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

    private fun collapsePairingPanel() {
        pairingCard.visibility = View.GONE
        collapsedBar.visibility = View.VISIBLE
    }

    private fun expandPairingPanel() {
        pairingCard.visibility = View.VISIBLE
        collapsedBar.visibility = View.GONE
    }

    private fun actionButton(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(38, 57, 79))
            setOnClickListener { action() }
        }

    private fun rounded(color: Int, radius: Int) =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius.toFloat()
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        controller.close()
        super.onDestroy()
    }
}
