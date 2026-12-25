package com.risticn.sbidclient

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Phase 1: scans for BLE beacons named NOBET and logs their signal strength (RSSI).
 * It does not change the device status yet.
 */
class BeaconScanner(
    private val context: Context,
    private val scope: CoroutineScope
) {

    companion object {
        private const val TAG = "SBID_BLE"
        const val BEACON_NAME = "NOBET"
        // NOBET restriction threshold
        // Restriction active when RSSI >= -86 dBm
        private const val RESTRICTION_RSSI_THRESHOLD = -76
        // Release restriction only when the average RSSI falls below -80 dBm
        private const val RELEASE_RSSI_THRESHOLD = -80

        // Release restriction if no beacon is detected for 10 seconds
        private const val BEACON_TIMEOUT_MS = 10_000L

        // RSSI averaging window
        private const val RSSI_WINDOW_MS = 5_000L
        // Restart the scan regularly so Android does not downgrade a long-running scan
        private const val RESTART_INTERVAL_MS = 10 * 60 * 1000L

        // Log each beacon at most once per second
        private const val LOG_INTERVAL_MS = 1_000L
    }

    private val bluetoothManager =
        context.getSystemService(BluetoothManager::class.java)

    @Volatile
    private var scanning = false

    private var restartJob: Job? = null
    private var timeoutJob: Job? = null
    private var receiverRegistered = false
    private val lastLogTime = HashMap<String, Long>()
    // Recent NOBET RSSI measurements
    private val rssiSamples = ArrayDeque<Pair<Long, Int>>()

    // Time of the last detected NOBET advertisement
    private var lastBeaconSeenTime = 0L

    // Current NOBET restriction state
    @Volatile
    private var nobetRestrictionActive = false
    /**
     * Returns whether the NOBET restriction is currently active.
     * Safe to read from the heartbeat service.
     */
    fun isRestrictionActive(): Boolean {
        return nobetRestrictionActive
    }

    /**
     * Returns the current average NOBET RSSI (dBm), rounded,
     * or null if no beacon has been seen recently.
     * Safe to read from the heartbeat service.
     */
    fun getAverageRssi(): Int? {
        synchronized(rssiSamples) {
            if (rssiSamples.isEmpty()) {
                return null
            }
            return Math.round(rssiSamples.map { it.second }.average()).toInt()
        }
    }

    private val scanCallback = object : ScanCallback() {

        override fun onScanResult(callbackType: Int, result: ScanResult) {

            val address = result.device.address
            val now = SystemClock.elapsedRealtime()
            // Record every NOBET advertisement for RSSI averaging
            synchronized(rssiSamples) {
                lastBeaconSeenTime = now

                rssiSamples.addLast(now to result.rssi)

                // Keep only measurements from the last 5 seconds
                while (rssiSamples.isNotEmpty() &&
                    now - rssiSamples.first().first > RSSI_WINDOW_MS
                ) {
                    rssiSamples.removeFirst()
                }
            }

            // Calculate average RSSI and update NOBET restriction state
            synchronized(rssiSamples) {
                if (rssiSamples.isNotEmpty()) {

                    val averageRssi = rssiSamples
                        .map { it.second }
                        .average()

                    val shouldRestrict = if (nobetRestrictionActive) {
                        // Keep restriction active until signal becomes weaker than -80 dBm
                        averageRssi >= RELEASE_RSSI_THRESHOLD
                    } else {
                        // Activate restriction when signal reaches -76 dBm or stronger
                        averageRssi >= RESTRICTION_RSSI_THRESHOLD
                    }

                    if (shouldRestrict != nobetRestrictionActive) {
                        nobetRestrictionActive = shouldRestrict
                        SbidStatus.setNobetRestriction(shouldRestrict)

                        Log.d(
                            TAG,
                            "NOBET restriction ${if (shouldRestrict) "ACTIVE" else "LIFTED"} " +
                                    "(average RSSI=%.2f dBm, threshold=%d dBm)"
                                        .format(averageRssi, RESTRICTION_RSSI_THRESHOLD)
                        )
                    }
                }
            }
            synchronized(lastLogTime) {
                val last = lastLogTime[address] ?: 0L
                if (now - last < LOG_INTERVAL_MS) {
                    return
                }
                lastLogTime[address] = now
            }

            Log.d(
                TAG,
                "Beacon seen: name=${result.scanRecord?.deviceName} " +
                        "address=$address rssi=${result.rssi} dBm"
            )
        }

        override fun onScanFailed(errorCode: Int) {
            if (errorCode == ScanCallback.SCAN_FAILED_ALREADY_STARTED) {
                // A scan with this callback is still running, so we are in fact scanning
                scanning = true
                Log.w(TAG, "Beacon scan already running (errorCode=$errorCode), keeping it")
                return
            }
            scanning = false
            Log.e(TAG, "Beacon scan failed: errorCode=$errorCode")
        }
    }

    private val bluetoothStateReceiver = object : BroadcastReceiver() {

        override fun onReceive(ctx: Context, intent: Intent) {

            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {

                BluetoothAdapter.STATE_ON -> {
                    Log.d(TAG, "Bluetooth switched on")
                    startScan()
                }

                BluetoothAdapter.STATE_OFF -> {
                    // Android may keep BLE scanning alive while Bluetooth is "off"
                    // (Location > Bluetooth scanning), so stop our scan explicitly
                    stopScan(force = true)
                    Log.d(TAG, "Bluetooth switched off, beacon scan stopped")
                }
            }
        }
    }

    /** Safe to call many times: starts only what is not already running. */
    fun start() {

        if (!receiverRegistered) {
            ContextCompat.registerReceiver(
                context,
                bluetoothStateReceiver,
                IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        }

        startScan()

        // Monitor beacon disappearance independently of scan results
        if (timeoutJob?.isActive != true) {
            timeoutJob = scope.launch {
                while (isActive) {
                    delay(1_000L)

                    val now = SystemClock.elapsedRealtime()

                    synchronized(rssiSamples) {
                        if (lastBeaconSeenTime > 0L &&
                            now - lastBeaconSeenTime >= BEACON_TIMEOUT_MS
                        ) {
                            rssiSamples.clear()
                            lastBeaconSeenTime = 0L

                            if (nobetRestrictionActive) {
                                nobetRestrictionActive = false

                                // Immediately notify the UI that the restriction has been lifted
                                SbidStatus.setNobetRestriction(false)

                                Log.d(
                                    TAG,
                                    "NOBET restriction LIFTED (beacon not detected for 10 seconds)"
                                )
                            }
                        }
                    }
                }
            }
        }

        if (restartJob?.isActive != true) {
            restartJob = scope.launch {
                while (isActive) {
                    delay(RESTART_INTERVAL_MS)
                    if (scanning) {
                        Log.d(TAG, "Restarting beacon scan (periodic)")
                        stopScan()
                        startScan()
                    }
                }
            }
        }
    }

    fun stop() {

        restartJob?.cancel()
        timeoutJob?.cancel()
        stopScan()

        if (receiverRegistered) {
            try {
                context.unregisterReceiver(bluetoothStateReceiver)
            } catch (e: Exception) {
                Log.w(TAG, "Bluetooth receiver unregister failed: ${e.message}")
            }
            receiverRegistered = false
        }
    }

    private fun hasScanPermission(): Boolean {

        val permission =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Manifest.permission.BLUETOOTH_SCAN
            } else {
                Manifest.permission.ACCESS_FINE_LOCATION
            }

        return ContextCompat.checkSelfPermission(context, permission) ==
                PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    private fun startScan() {

        if (scanning) {
            return
        }

        if (!hasScanPermission()) {
            Log.w(TAG, "Nearby devices permission missing, beacon scan not started")
            return
        }

        val adapter = bluetoothManager?.adapter

        if (adapter == null || !adapter.isEnabled) {
            Log.w(TAG, "Bluetooth is off, beacon scan not started")
            return
        }

        val scanner = adapter.bluetoothLeScanner

        if (scanner == null) {
            Log.w(TAG, "Bluetooth LE scanner not available")
            return
        }

        val filters = listOf(
            ScanFilter.Builder()
                .setDeviceName(BEACON_NAME)
                .build()
        )

        // Low latency for calibration in phase 1; will be tuned for battery later
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        try {
            // Clear any scan still registered with this callback (e.g. after Bluetooth off/on)
            try {
                scanner.stopScan(scanCallback)
            } catch (e: Exception) {
                // Nothing was registered: safe to ignore
            }
            scanner.startScan(filters, settings, scanCallback)
            scanning = true
            Log.d(TAG, "Beacon scan started (filter name=$BEACON_NAME)")
        } catch (e: Exception) {
            Log.e(
                TAG,
                "Could not start beacon scan: ${e.javaClass.simpleName}: ${e.message}"
            )
        }
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    private fun stopScan(force: Boolean = false) {
        if (!scanning && !force) {
            return
        }


        scanning = false

        try {
            bluetoothManager?.adapter?.bluetoothLeScanner?.stopScan(scanCallback)
            Log.d(TAG, "Beacon scan stopped")
        } catch (e: Exception) {
            Log.w(TAG, "Beacon scan stop failed: ${e.message}")
        }
    }
}