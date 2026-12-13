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

            Log.d(TAG, "Service loop started")

            try {
                while (isActive) {
                    Log.d(
                        TAG,
                        "Service tick: SBID Wi-Fi = ${isOnSbidWifi()}"
                    )
                    delay(30_000)
                }
            } finally {
                Log.d(TAG, "Service loop stopped")
            }
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        Log.d(TAG, "Service destroyed")
        super.onDestroy()
    }

    // TEMPORARY: test-only SSID check. Step 10 will share one check
    // between the Activity and the service.
    @Suppress("DEPRECATION")
    private fun isOnSbidWifi(): Boolean {

        val wifiManager =
            applicationContext.getSystemService(
                Context.WIFI_SERVICE
            ) as android.net.wifi.WifiManager

        if (!wifiManager.isWifiEnabled) {
            return false
        }

        val ssid = wifiManager.connectionInfo
            .ssid
            ?.removeSurrounding("\"")

        Log.d(TAG, "Service detected SSID: $ssid")

        return ssid == "SBID"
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