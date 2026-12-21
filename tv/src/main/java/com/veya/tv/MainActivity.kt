package com.veya.tv

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.accessibilityservice.AccessibilityServiceInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.view.Gravity
import java.security.SecureRandom

class MainActivity : Activity() {
    private lateinit var codeView: TextView
    private lateinit var statusView: TextView
    private lateinit var accessibilityView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("veya_tv", MODE_PRIVATE)
        val pin = (100000 + SecureRandom().nextInt(900000)).toString()
        prefs.edit()
            .putString("pair_code", pin)
            .putBoolean("connected", false)
            .putString("connection_message", "Preparing Bluetooth receiver")
            .apply()
        buildUi(pin)
        prepareBluetooth()
    }

    private fun buildUi(pin: String) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(44, 34, 44, 30)
            setBackgroundColor(Color.rgb(12, 18, 29))
        }
        root.addView(TextView(this).apply {
            text = "VEYA TV"; textSize = 14f; letterSpacing = 0.3f
            setTextColor(Color.rgb(91, 207, 232)); setTypeface(null, 1)
        })
        root.addView(TextView(this).apply {
            text = "Pair your phone"; textSize = 30f; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER; setPadding(0, 8, 0, 4)
        })
        root.addView(TextView(this).apply {
            text = "Enter this code in Veya Remote on your phone"; textSize = 15f
            setTextColor(Color.rgb(185, 199, 218)); gravity = Gravity.CENTER
        })
        codeView = TextView(this).apply {
            text = pin; textSize = 54f; letterSpacing = 0.22f
            setTextColor(Color.rgb(110, 224, 239)); gravity = Gravity.CENTER
            setPadding(0, 20, 0, 18); setTypeface(null, 1)
        }
        root.addView(codeView)
        statusView = TextView(this).apply {
            text = "Preparing Bluetooth receiver…"; textSize = 15f
            setTextColor(Color.rgb(190, 204, 221)); gravity = Gravity.CENTER
            setPadding(0, 8, 0, 14)
        }
        root.addView(statusView)
        accessibilityView = TextView(this).apply {
            text = "Remote control permission: checking…"; textSize = 14f
            setTextColor(Color.rgb(255, 207, 112)); gravity = Gravity.CENTER
            setPadding(0, 5, 0, 14)
        }
        root.addView(accessibilityView)
        root.addView(tvButton("Enable Veya remote control") { openAccessibilitySettings() },
            LinearLayout.LayoutParams(360, 54).apply { topMargin = 8 })
        root.addView(tvButton("Open TV Bluetooth settings") { openBluetoothSettings() },
            LinearLayout.LayoutParams(360, 50).apply { topMargin = 8 })
        root.addView(TextView(this).apply {
            text = "Keep this app open until your phone connects. After pairing, the receiver runs in the background."
            textSize = 13f; setTextColor(Color.rgb(145, 160, 180)); gravity = Gravity.CENTER
            setPadding(18, 20, 18, 0)
        })
        setContentView(root)
        updateAccessibilityStatus()
    }

    private fun tvButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 15f
        setTextColor(Color.WHITE)
        backgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(37, 58, 82))
        setOnClickListener { action() }
    }

    private fun prepareBluetooth() {
        val adapter = BluetoothAdapter.getDefaultAdapter()
        if (adapter == null) {
            statusView.text = "This TV does not expose a Bluetooth adapter to apps."
            return
        }
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), 201)
            return
        }
        try {
            if (!adapter.isEnabled) {
                statusView.text = "Turn on Bluetooth in TV Settings, then reopen Veya TV."
                startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                return
            }
            val service = Intent(this, RemoteServerService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(service) else startService(service)
            statusView.text = "Bluetooth receiver is starting. Allow the discoverability prompt."
            requestDiscoverable()
        } catch (e: SecurityException) {
            statusView.text = "Bluetooth permission missing. Allow Nearby devices and retry."
        } catch (e: Exception) {
            statusView.text = "Could not start receiver: " + (e.message ?: "Bluetooth error")
        }
    }

    private fun openAccessibilitySettings() {
        launchSettings(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            "TV Settings > Accessibility > Downloaded/Installed services > Veya TV Remote Control ON ചെയ്യുക."
        )
    }

    private fun openBluetoothSettings() {
        launchSettings(
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
            "TV Settings > Bluetooth / Remotes & Accessories തുറന്ന് visibility അല്ലെങ്കിൽ Pair new device ഓൺ ചെയ്യുക."
        )
    }

    private fun launchSettings(intent: Intent, fallbackMessage: String) {
        try {
            if (intent.resolveActivity(packageManager) != null) {
                startActivity(intent)
                return
            }
        } catch (_: Exception) { }

        try {
            val generalSettings = Intent(Settings.ACTION_SETTINGS)
            if (generalSettings.resolveActivity(packageManager) != null) {
                startActivity(generalSettings)
                statusView.text = fallbackMessage
                return
            }
        } catch (_: Exception) { }

        statusView.text = fallbackMessage
    }

    private fun requestDiscoverable() {
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_ADVERTISE), 203)
            statusView.text = "Allow Bluetooth visibility permission, or enable TV visibility in Bluetooth settings."
            return
        }
        try {
            val intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
            }
            if (intent.resolveActivity(packageManager) != null) {
                startActivityForResult(intent, 202)
            } else {
                openBluetoothSettings()
            }
        } catch (_: Exception) {
            openBluetoothSettings()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            201 -> {
                if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                    prepareBluetooth()
                } else {
                    statusView.text = "Bluetooth Connect permission is required. Allow it in Veya TV app settings."
                }
            }
            203 -> {
                if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                    requestDiscoverable()
                } else {
                    statusView.text = "Bluetooth receiver can still run. Turn on TV visibility in Bluetooth settings."
                    openBluetoothSettings()
                }
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 202) {
            statusView.text = if (resultCode > 0) {
                "Bluetooth is discoverable. Find this TV from Veya Remote."
            } else "Discoverability was not allowed. Try again or enable visibility in TV Bluetooth settings."
        }
    }

    override fun onResume() {
        super.onResume()
        updateAccessibilityStatus()
        val prefs = getSharedPreferences("veya_tv", MODE_PRIVATE)
        if (prefs.getBoolean("connected", false)) {
            statusView.text = "Phone connected. Use Veya Remote on your phone."
        } else {
            val receiverMessage = prefs.getString("connection_message", "") ?: ""
            if (receiverMessage.isNotBlank()) statusView.text = receiverMessage
        }
    }

    private fun updateAccessibilityStatus() {
        if (!::accessibilityView.isInitialized) return

        val target = ComponentName(this, VeyaAccessibilityService::class.java)
        val enabledInSecureSettings = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        )?.split(':')?.any { flattened ->
            val stored = ComponentName.unflattenFromString(flattened)
            stored?.packageName == target.packageName && stored.className == target.className
        } == true

        val enabledInAccessibilityManager = try {
            val manager = getSystemService(ACCESSIBILITY_SERVICE) as AccessibilityManager
            manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { service ->
                    val info = service.resolveInfo?.serviceInfo
                    info?.packageName == target.packageName && info.name == target.className
                }
        } catch (_: Exception) {
            false
        }

        val enabled = enabledInSecureSettings || enabledInAccessibilityManager
        val serviceRunning = VeyaAccessibilityService.active != null

        accessibilityView.text = when {
            !enabled -> "Remote control permission: OFF — enable Veya TV Remote Control in TV Accessibility settings"
            serviceRunning -> "Remote control permission: enabled and running"
            else -> "Remote control permission: enabled — service starting; reopen Veya TV if needed"
        }
        accessibilityView.setTextColor(
            if (enabled && serviceRunning) Color.rgb(113, 220, 157)
            else Color.rgb(255, 207, 112)
        )
    }
}
