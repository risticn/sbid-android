package com.risticn.sbidclient

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class HeartbeatService : Service() {

    companion object {
        private const val TAG = "SBID_SERVICE"
        private const val CHANNEL_ID = "sbid_heartbeat"
        private const val NOTIFICATION_ID = 1

        private const val GREEN = 0xFF2E7D32
        private const val ORANGE = 0xFFEF6C00
        private const val RED = 0xFFC62828
        private const val GRAY = 0xFF888888
    }

    private val serviceScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var loopJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {

        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
        } catch (e: Exception) {
            Log.e(
                TAG,
                "Could not start foreground service: ${e.javaClass.simpleName}: ${e.message}"
            )
            stopSelf()
            return START_NOT_STICKY
        }

        // Guard against duplicate loops (e.g. Activity recreation calls start again)
        if (loopJob?.isActive == true) {
            Log.d(TAG, "Service already running, loop not duplicated")
            return START_NOT_STICKY
        }

        loopJob = serviceScope.launch {

            Log.d(TAG, "Service heartbeat loop started")

            val prefs =
                getSharedPreferences("sbid", Context.MODE_PRIVATE)

            try {
                while (isActive) {

                    // Token is re-read every cycle, so a fresh registration is picked up
                    val token = prefs.getString("device_token", null)

                    if (token == null) {
                        SbidStatus.set("NOT REGISTERED", GRAY)
                        delay(2_000)
                        continue
                    }

                    // Check whether connected to the required SBID Wi-Fi
                    if (!SbidApi.isConnectedToSBIDWifi(this@HeartbeatService)) {

                        SbidStatus.set(
                            "SBID WI-FI REQUIRED\n\nPlease connect to Wi-Fi network: SBID",
                            ORANGE
                        )

                        // Re-check every 2 seconds (maximum 30 seconds)
                        var waitedMs = 0L
                        while (
                            waitedMs < 30_000 &&
                            !SbidApi.isConnectedToSBIDWifi(this@HeartbeatService)
                        ) {
                            delay(2_000)
                            waitedMs += 2_000
                        }

                        if (SbidApi.isConnectedToSBIDWifi(this@HeartbeatService)) {
                            Log.d(
                                "SBID_HEARTBEAT",
                                "SBID Wi-Fi restored, resuming heartbeat"
                            )
                        }

                        continue
                    }

                    val deviceId = prefs.getInt("device_id", -1)

                    when (SbidApi.validateToken(token)) {

                        "VALID" -> {

                            val heartbeatOk =
                                SbidApi.sendHeartbeat(this@HeartbeatService, token)

                            val currentDeviceId = prefs.getInt("device_id", -1)

                            if (heartbeatOk) {

                                val time =
                                    java.text.SimpleDateFormat(
                                        "dd MMM yyyy, HH:mm:ss",
                                        java.util.Locale.getDefault()
                                    ).format(java.util.Date())

                                SbidStatus.heartbeatSucceeded(
                                    "Registration: Active\n" +
                                            "Device ID: $currentDeviceId\n" +
                                            "Server: Connected\n" +
                                            "Heartbeat: Successful",
                                    GREEN,
                                    time
                                )

                            } else {

                                SbidStatus.set(
                                    "REGISTRATION: VALID\n\n" +
                                            "DEVICE ID: $currentDeviceId\n\n" +
                                            "HEARTBEAT: FAILED\n\n" +
                                            "Device status could not be confirmed.",
                                    ORANGE
                                )
                            }
                        }

                        "DISABLED" -> {
                            SbidStatus.set(
                                "DEVICE DISABLED\n\nDevice ID: $deviceId",
                                RED
                            )
                        }

                        "SERVER_UNAVAILABLE" -> {
                            SbidStatus.set(
                                "SERVER UNAVAILABLE\n\nDevice ID: $deviceId\n\nWaiting for connection...",
                                ORANGE
                            )
                        }

                        "INVALID" -> {
                            SbidStatus.set(
                                "REGISTRATION VALIDATION FAILED\n\n" +
                                        "Stored token preserved.\n" +
                                        "Please contact the administrator.",
                                RED
                            )
                        }

                        else -> {
                            SbidStatus.set("UNKNOWN DEVICE STATUS", GRAY)
                        }
                    }

                    delay(30_000)
                }
            } finally {
                Log.d(TAG, "Service heartbeat loop stopped")
            }
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        Log.d(TAG, "Service destroyed")
        super.onDestroy()
    }

    private fun buildNotification(): Notification {

        val manager =
            getSystemService(NotificationManager::class.java)

        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "SBID heartbeat",
                NotificationManager.IMPORTANCE_LOW
            )
        )

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle("SBID")
            .setContentText("Device monitoring active")
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .build()
    }
}