package com.risticn.sbidclient

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.selects.select

class HeartbeatService : Service() {

    companion object {
        private const val TAG = "SBID_SERVICE"
        private const val CHANNEL_ID = "sbid_heartbeat"
        private const val NOTIFICATION_ID = 1

        private const val HEARTBEAT_INTERVAL_MS = 30_000L

        private const val GREEN = 0xFF2E7D32
        private const val ORANGE = 0xFFEF6C00
        private const val RED = 0xFFC62828
        private const val GRAY = 0xFF888888
    }

    private val serviceScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var loopJob: Job? = null

    // Wake-up signal from the Wi-Fi callback to the heartbeat loop.
    // CONFLATED: many quick Wi-Fi events become a single wake-up.
    private val wifiChanged = Channel<Unit>(Channel.CONFLATED)

    // Wake-up signal when the NOBET restriction turns on or off,
    // so the server is told immediately instead of at the next 30 s heartbeat
    private val nobetChanged = Channel<Unit>(Channel.CONFLATED)

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private var beaconScanner: BeaconScanner? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        registerWifiCallback()
        beaconScanner = BeaconScanner(this, serviceScope)

        // Send an immediate heartbeat whenever the NOBET restriction changes
        serviceScope.launch {
            SbidStatus.state
                .map { it.nobetRestricted }
                .distinctUntilChanged()
                .drop(1) // ignore the starting value, react only to changes
                .collect { active ->
                    Log.d(
                        "SBID_NOBET",
                        "NOBET restriction changed to ${if (active) "ACTIVE" else "LIFTED"}, sending heartbeat now"
                    )
                    nobetChanged.trySend(Unit)
                }
        }
    }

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
        // Start (or retry) the beacon scan, e.g. after the Nearby devices permission is granted
        beaconScanner?.start()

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
                    // Read the current NOBET proximity restriction state
                    val nobetRestricted =
                        beaconScanner?.isRestrictionActive() == true

                    val nobetRssi = beaconScanner?.getAverageRssi()

                    Log.d(
                        "SBID_NOBET",
                        "NOBET restriction state: ${if (nobetRestricted) "ACTIVE" else "LIFTED"}, " +
                                "average RSSI=${nobetRssi ?: "none"} dBm"
                    )
                    when (SbidApi.validateToken(token)) {

                        "VALID" -> {

                            val heartbeatOk =
                                SbidApi.sendHeartbeat(
                                    this@HeartbeatService,
                                    token,
                                    nobetRestricted,
                                    nobetRssi
                                )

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

                    // Wait 30 s, but return early if SBID Wi-Fi is lost
                    waitForNextHeartbeat()
                }

            } finally {
                Log.d(TAG, "Service heartbeat loop stopped")
            }
        }

        return START_NOT_STICKY
    }

    /**
     * Waits until the next heartbeat is due (30 s).
     * A Wi-Fi event wakes it early: if SBID Wi-Fi is gone it returns at once,
     * otherwise it keeps waiting the remaining time, so no extra heartbeats are sent.
     */
    private suspend fun waitForNextHeartbeat() {

        val deadline = SystemClock.elapsedRealtime() + HEARTBEAT_INTERVAL_MS

        while (true) {

            val remaining = deadline - SystemClock.elapsedRealtime()

            if (remaining <= 0) {
                return
            }

            // Wait for whichever comes first: Wi-Fi change, NOBET change or timeout
            val reason = withTimeoutOrNull(remaining) {
                select<String> {
                    wifiChanged.onReceive { "WIFI" }
                    nobetChanged.onReceive { "NOBET" }
                }
            }

            when (reason) {
                "NOBET" -> {
                    // Restriction changed: send a heartbeat now
                    return
                }

                "WIFI" -> {
                    if (sbidWifiLostAfterChange()) {
                        Log.d("SBID_WIFI", "SBID Wi-Fi lost, skipping heartbeat wait")
                        return
                    }
                }

                // null = 30 s timeout reached, the loop returns at the top
            }
        }
    }

    /**
     * Android may report the old SSID for a moment after the network drops,
     * so re-check up to 5 times over about 2 seconds.
     */
    private suspend fun sbidWifiLostAfterChange(): Boolean {

        repeat(5) { attempt ->

            if (!SbidApi.isConnectedToSBIDWifi(this@HeartbeatService)) {
                return true
            }

            if (attempt < 4) {
                delay(500)
            }
        }

        return false
    }

    private fun registerWifiCallback() {

        val connectivityManager =
            getSystemService(ConnectivityManager::class.java)

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {

            override fun onAvailable(network: Network) {
                Log.d("SBID_WIFI", "Wi-Fi network available")
                wifiChanged.trySend(Unit)
            }

            override fun onLost(network: Network) {
                Log.d("SBID_WIFI", "Wi-Fi network lost")
                wifiChanged.trySend(Unit)
            }
        }

        try {
            connectivityManager.registerNetworkCallback(request, callback)
            networkCallback = callback
            Log.d(TAG, "Wi-Fi change callback registered")
        } catch (e: Exception) {
            // Heartbeat still works without it, Wi-Fi loss is then found within 30 s
            Log.e(
                TAG,
                "Could not register Wi-Fi callback: ${e.javaClass.simpleName}: ${e.message}"
            )
        }
    }

    private fun unregisterWifiCallback() {

        val callback = networkCallback ?: return

        try {
            getSystemService(ConnectivityManager::class.java)
                .unregisterNetworkCallback(callback)
            Log.d(TAG, "Wi-Fi change callback unregistered")
        } catch (e: Exception) {
            Log.w(
                TAG,
                "Wi-Fi callback unregister failed: ${e.javaClass.simpleName}: ${e.message}"
            )
        }

        networkCallback = null
    }

    override fun onDestroy() {
        beaconScanner?.stop()
        unregisterWifiCallback()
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