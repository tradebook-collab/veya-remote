package com.veya.tv

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Optional setup helper only. The phone is the Bluetooth HID keyboard/remote;
 * Android TV's native Bluetooth settings handles pairing and input.
 */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(36, 32, 36, 32)
            setBackgroundColor(Color.rgb(12, 18, 29))
        }

        root.addView(TextView(this).apply {
            text = "VEYA TV SETUP"
            textSize = 18f
            setTextColor(Color.rgb(91, 207, 232))
            gravity = Gravity.CENTER
        })

        root.addView(TextView(this).apply {
            text = "Veya Remote now connects as a standard Bluetooth keyboard/remote.\n\nNo Veya accessibility service is needed on this TV. Pair the phone from Android TV Bluetooth settings."
            textSize = 17f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(10, 24, 10, 24)
        })

        root.addView(Button(this).apply {
            text = "Open TV Bluetooth settings"
            isAllCaps = false
            setOnClickListener { openBluetoothSettings() }
        }, LinearLayout.LayoutParams(360, 60).apply { topMargin = 12 })

        root.addView(TextView(this).apply {
            text = "On the phone: open Veya Remote → Make discoverable.\nOn this TV: choose Add accessory and select the phone (for example, POCO M3)."
            textSize = 14f
            setTextColor(Color.rgb(175, 190, 208))
            gravity = Gravity.CENTER
            setPadding(16, 24, 16, 0)
        })

        setContentView(root)
    }

    private fun openBluetoothSettings() {
        try {
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (_: Exception) { }
        }
    }
}
