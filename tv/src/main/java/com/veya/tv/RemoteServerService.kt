package com.veya.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.security.SecureRandom
import java.util.UUID
import kotlin.concurrent.thread

class RemoteServerService : Service() {
    companion object {
        private const val CHANNEL_ID = "veya_tv_receiver"
        private const val NOTIFICATION_ID = 48
        private val SERVICE_UUID: UUID = UUID.fromString("b37a72b0-7e14-4a4f-9b54-564559415241")
    }

    @Volatile private var running = false
    @Volatile private var serverSocket: BluetoothServerSocket? = null
    @Volatile private var clientSocket: BluetoothSocket? = null
    private var serverThread: Thread? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Starting Bluetooth receiver"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!running) startServer()
        return START_STICKY
    }

    private fun startServer() {
        running = true
        serverThread = thread(name = "VeyaTVBluetoothServer", isDaemon = true) {
            try {
                val adapter = BluetoothAdapter.getDefaultAdapter()
                    ?: throw IllegalStateException("Bluetooth adapter not found")
                if (!adapter.isEnabled) throw IllegalStateException("Bluetooth is off")

                val listener = adapter.listenUsingInsecureRfcommWithServiceRecord("Veya TV Remote", SERVICE_UUID)
                serverSocket = listener
                setState(false, "Bluetooth receiver ready — waiting for phone")
                updateNotification("Waiting for phone")

                while (running) {
                    val client = listener.accept()
                    clientSocket = client
                    try {
                        handleClient(client)
                    } catch (e: Exception) {
                        if (running) setState(false, "Bluetooth session ended: " + (e.message ?: "connection error"))
                    } finally {
                        try { client.close() } catch (_: Exception) { }
                        if (clientSocket === client) clientSocket = null
                    }
                }
            } catch (e: SecurityException) {
                setState(false, "Bluetooth permission missing — open Veya TV and grant Nearby devices")
                updateNotification("Bluetooth permission required")
            } catch (e: Exception) {
                if (running) {
                    setState(false, "Receiver error: " + (e.message ?: "Bluetooth error"))
                    updateNotification("Receiver stopped — reopen Veya TV")
                }
            } finally {
                try { serverSocket?.close() } catch (_: Exception) { }
                serverSocket = null
                running = false
            }
        }
    }

    private fun handleClient(client: BluetoothSocket) {
        val input = BufferedReader(InputStreamReader(client.inputStream, Charsets.UTF_8))
        val output = BufferedWriter(OutputStreamWriter(client.outputStream, Charsets.UTF_8))
        val prefs = getSharedPreferences("veya_tv", MODE_PRIVATE)
        val first = input.readLine()
        if (first.isNullOrBlank()) {
            output.write("NO|NO_HANDSHAKE\n")
            output.flush()
            setState(false, "Phone connected without a pairing request")
            return
        }

        val parts = first.split("|", limit = 2)
        val command = parts.firstOrNull().orEmpty()
        val value = parts.getOrNull(1).orEmpty()
        val remoteAddress = try { client.remoteDevice.address } catch (_: Exception) { "" }
        val token: String

        when (command) {
            "PAIR" -> {
                val savedPin = prefs.getString("pair_code", "") ?: ""
                if (value.length != 6 || value != savedPin) {
                    output.write("NO|CODE\n")
                    output.flush()
                    setState(false, "Incorrect pairing code")
                    return
                }
                token = createPairToken()
                prefs.edit()
                    .putString("trusted_phone_token", token)
                    .putString("trusted_phone_address", remoteAddress)
                    .apply()
            }
            "RESUME" -> {
                val savedToken = prefs.getString("trusted_phone_token", "") ?: ""
                val savedAddress = prefs.getString("trusted_phone_address", "") ?: ""
                if (value.isBlank() || value != savedToken || remoteAddress.isBlank() || remoteAddress != savedAddress) {
                    output.write("NO|REPAIR_REQUIRED\n")
                    output.flush()
                    setState(false, "Saved phone not recognized — pair again using the TV code")
                    return
                }
                token = savedToken
            }
            else -> {
                output.write("NO|UNKNOWN_REQUEST\n")
                output.flush()
                return
            }
        }

        val controlsReady = VeyaAccessibilityService.active != null
        output.write("OK|Veya TV|$token|" + if (controlsReady) "READY\n" else "ACCESSIBILITY_OFF\n")
        output.flush()

        setState(
            true,
            if (controlsReady) "Phone connected — remote control ready"
            else "Phone connected — enable Veya TV Remote Control in Accessibility settings"
        )
        updateNotification(if (controlsReady) "Phone connected — controls ready" else "Phone connected — Accessibility required")

        Handler(Looper.getMainLooper()).postDelayed({
            VeyaAccessibilityService.active?.performGlobalAction(
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
            )
        }, 300)

        while (running) {
            val line = input.readLine() ?: break
            val service = VeyaAccessibilityService.active
            val result = service?.executeRemoteCommand(line) ?: "ACCESSIBILITY_NOT_ENABLED"
            output.write("ACK|" + result.replace("\n", " ").replace("\r", " ") + "\n")
            output.flush()
        }

        setState(false, "Phone disconnected — receiver still waiting")
        updateNotification("Waiting for phone")
    }

    private fun createPairToken(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun setState(connected: Boolean, message: String) {
        getSharedPreferences("veya_tv", MODE_PRIVATE).edit()
            .putBoolean("connected", connected)
            .putString("connection_message", message)
            .apply()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "Veya TV receiver", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String): Notification {
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java),
            if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE else PendingIntent.FLAG_UPDATE_CURRENT
        )
        return if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("Veya TV")
                .setContentText(message)
                .setContentIntent(open)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("Veya TV")
                .setContentText(message)
                .setContentIntent(open)
                .setOngoing(true)
                .build()
        }
    }

    private fun updateNotification(message: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(message))
    }

    override fun onDestroy() {
        running = false
        try { clientSocket?.close() } catch (_: Exception) { }
        try { serverSocket?.close() } catch (_: Exception) { }
        serverThread?.interrupt()
        setState(false, "Receiver stopped")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
