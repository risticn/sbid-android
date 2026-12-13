package com.risticn.sbidclient

import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.risticn.sbidclient.ui.theme.SBIDClientTheme
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import androidx.compose.runtime.LaunchedEffect
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.os.Build
import androidx.core.content.ContextCompat
import android.content.Intent
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Card
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext


class MainActivity : ComponentActivity() {

    private val serverUrl = SbidApi.REGISTER_URL

    private fun isConnectedToSBIDWifi(): Boolean =
        SbidApi.isConnectedToSBIDWifi(applicationContext)

    private fun validateToken(token: String): String =
        SbidApi.validateToken(token)

    private fun sendHeartbeat(token: String): Boolean =
        SbidApi.sendHeartbeat(applicationContext, token)

    override fun onCreate(savedInstanceState: Bundle?) {

        super.onCreate(savedInstanceState)

        val permissionsToRequest = mutableListOf<String>()

        if (
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            permissionsToRequest.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (permissionsToRequest.isNotEmpty()) {
            requestPermissions(
                permissionsToRequest.toTypedArray(),
                1001
            )
        }

        // Start the background service (step 9: test-only, sends no heartbeat)
        if (
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            ContextCompat.startForegroundService(
                this,
                Intent(this, HeartbeatService::class.java)
            )
        }

        setContent {
            SBIDClientTheme {
            // Track whether this device has a registration token
                var isDeviceRegistered by remember {
                    mutableStateOf(
                        getSharedPreferences("sbid", MODE_PRIVATE)
                            .getString("device_token", null)
                                != null
                    )
                }

                var statusText by remember {
                    mutableStateOf("Checking registration...")
                }

                var statusColor by remember {
                    mutableStateOf(Color.Gray)
                }

                var lastHeartbeatTime by remember {
                    mutableStateOf("Never")
                }


                var isSBIDWifiConnected by remember {
                    mutableStateOf(isConnectedToSBIDWifi())
                }

                LaunchedEffect(Unit) {
                    while (true) {
                        isSBIDWifiConnected = isConnectedToSBIDWifi()
                        kotlinx.coroutines.delay(2000)
                    }
                }
                LaunchedEffect(isDeviceRegistered) {

                    val prefs =
                        getSharedPreferences(
                            "sbid",
                            MODE_PRIVATE
                        )

                    val token =
                        prefs.getString(
                            "device_token",
                            null
                        )

                    if (token != null) {
                        withContext(Dispatchers.IO) {

                            android.util.Log.d(
                                "SBID_HEARTBEAT",
                                "Heartbeat coroutine started"
                            )

                            try {
                                while (coroutineContext.isActive) {

                                    // Check whether connected to the required SBID Wi-Fi
                                    if (!isConnectedToSBIDWifi()) {
                                        withContext(Dispatchers.Main) {
                                            statusColor = Color(0xFFEF6C00)
                                            statusText =
                                                "SBID WI-FI REQUIRED\n\nPlease connect to Wi-Fi network: SBID"
                                        }

                                        // Re-check every 2 seconds (maximum 30 seconds)
                                        // so the heartbeat resumes quickly after reconnecting
                                        var waitedMs = 0L
                                        while (waitedMs < 30_000 && !isConnectedToSBIDWifi()) {
                                            delay(2_000)
                                            waitedMs += 2_000
                                        }

                                        if (isConnectedToSBIDWifi()) {
                                            android.util.Log.d(
                                                "SBID_HEARTBEAT",
                                                "SBID Wi-Fi restored, resuming heartbeat"
                                            )
                                        }

                                        continue
                                    }

                                // Connected to SBID Wi-Fi, continue validation
                                val validationResult =
                                    validateToken(token)

                                val deviceId =
                                    prefs.getInt(
                                        "device_id",
                                        -1
                                    )

                                when (validationResult) {

                                    "VALID" -> {

                                        val heartbeatOk =
                                            sendHeartbeat(token)

                                        val currentDeviceId =
                                            prefs.getInt(
                                                "device_id",
                                                -1
                                            )

                                        runOnUiThread {

                                            if (heartbeatOk) {

                                                statusColor = Color(0xFF2E7D32)
                                                lastHeartbeatTime =
                                                    java.text.SimpleDateFormat(
                                                        "dd MMM yyyy, HH:mm:ss",
                                                        java.util.Locale.getDefault()
                                                    ).format(java.util.Date())

                                                statusText =
                                                    "Registration: Active\n" +
                                                            "Device ID: $currentDeviceId\n" +
                                                            "Server: Connected\n" +
                                                            "Heartbeat: Successful"

                                            } else {
                                                statusColor = Color(0xFFEF6C00)
                                                statusText =
                                                    "REGISTRATION: VALID\n\n" +
                                                            "DEVICE ID: $currentDeviceId\n\n" +
                                                            "HEARTBEAT: FAILED\n\n" +
                                                            "Device status could not be confirmed."
                                            }
                                        }
                                    }

                                    "DISABLED" -> {

                                        runOnUiThread {
                                            statusColor = Color(0xFFC62828)
                                            statusText =
                                                "DEVICE DISABLED\n\nDevice ID: $deviceId"
                                        }
                                    }
                                    "SERVER_UNAVAILABLE" -> {

                                        runOnUiThread {
                                            statusColor = Color(0xFFEF6C00)
                                            statusText =
                                                "SERVER UNAVAILABLE\n\nDevice ID: $deviceId\n\nWaiting for connection..."

                                        }

                                    }
                                    "INVALID" -> {

                                        runOnUiThread {
                                            statusColor = Color(0xFFC62828)
                                            statusText =
                                                "REGISTRATION VALIDATION FAILED\n\n" +
                                                        "Stored token preserved.\n" +
                                                        "Please contact the administrator."
                                        }

                                    }
                                    else -> {
                                        runOnUiThread {
                                            statusText = "UNKNOWN DEVICE STATUS"
                                        }
                                    }

                                }

                                    delay(30_000)
                                }
                            } finally {
                                android.util.Log.d(
                                    "SBID_HEARTBEAT",
                                    "Heartbeat coroutine stopped"
                                )
                            }
                        }

                    } else {
                        statusText = "NOT REGISTERED"
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {

                        if (!isSBIDWifiConnected) {

                            Button(
                                onClick = {
                                    val intent = Intent(
                                        Settings.Panel.ACTION_WIFI
                                    )

                                    startActivity(intent)
                                }
                            ) {
                                Text("Connect to SBID Wi-Fi")
                            }

                            Spacer(
                                modifier = Modifier.height(20.dp)
                            )
                        }
                        if (!isDeviceRegistered) {
                            Button(
                                onClick = {

                                    Thread {
                                        if (!isConnectedToSBIDWifi()) {

                                            runOnUiThread {
                                                statusText =
                                                    "SBID WI-FI REQUIRED\n\nPlease connect to Wi-Fi network: SBID"
                                            }

                                        } else {

                                            try {

                                                val androidId =
                                                    Settings.Secure.getString(
                                                        contentResolver,
                                                        Settings.Secure.ANDROID_ID
                                                    )

                                                val connection =
                                                    URL(serverUrl)
                                                        .openConnection() as HttpURLConnection

                                                try {

                                                    connection.requestMethod = "POST"
                                                connection.connectTimeout = 5000
                                                connection.readTimeout = 5000
                                                connection.setRequestProperty(
                                                    "Content-Type",
                                                    "application/json"
                                                )

                                                connection.doOutput = true

                                                val payload = JSONObject()

                                                payload.put(
                                                    "android_id",
                                                    androidId
                                                )

                                                payload.put(
                                                    "device_name",
                                                    android.os.Build.MODEL
                                                )

                                                payload.put(
                                                    "app_version",
                                                    "1.0"
                                                )

                                                OutputStreamWriter(
                                                    connection.outputStream
                                                ).use {
                                                    it.write(payload.toString())
                                                }

                                                val response =
                                                    connection.inputStream
                                                        .bufferedReader()
                                                        .use { it.readText() }

                                                val json =
                                                    JSONObject(response)

                                                val token =
                                                    json.getString("token")

                                                val deviceId =
                                                    json.getInt("device_id")

                                                val prefs =
                                                    getSharedPreferences(
                                                        "sbid",
                                                        MODE_PRIVATE
                                                    )

                                                prefs.edit()
                                                    .putString(
                                                        "device_token",
                                                        token
                                                    )
                                                    .putInt(
                                                        "device_id",
                                                        deviceId
                                                    )
                                                    .apply()

                                                sendHeartbeat(token)

                                                    runOnUiThread {
                                                        isDeviceRegistered = true
                                                        statusText =
                                                            "SUCCESS\n\nToken:\n$token"
                                                    }

                                                } finally {
                                                    connection.disconnect()
                                                }

                                            } catch (e: Exception) {

                                                runOnUiThread {
                                                    statusText =
                                                        "ERROR:\n${e.message}"
                                                }
                                            }

                                        } // Close else block

                                    }.start() // Close Thread

                                } // Close onClick

                            ) {
                                Text("Register Device")
                            }
                        } // End of if (!isDeviceRegistered)


                        Spacer(
                            modifier = Modifier.height(20.dp)
                        )

                        Card(
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp)
                            ) {
                                Text(
                                    text = "DEVICE STATUS",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )

                                Spacer(
                                    modifier = Modifier.height(16.dp)
                                )

                                Text(
                                    text = statusText,
                                    fontSize = 16.sp,
                                    lineHeight = 26.sp,
                                    color = statusColor
                                )
                            }
                        }

                        if (lastHeartbeatTime != "Never") {

                            Spacer(
                                modifier = Modifier.height(20.dp)
                            )

                            Text(
                                text = "Last successful heartbeat: $lastHeartbeatTime",
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                    }
                }
            }
        }
    }
}