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

    // CHANGE THIS TO YOUR WINDOWS IP
    private val baseUrl = "https://sbid.ristic.org.uk"

    private val serverUrl =
        "$baseUrl/api/v1/register"

    private val validateUrl =
        "$baseUrl/api/v1/validate"

    private val heartbeatUrl =
        "$baseUrl/api/v1/heartbeat"

    @Suppress("DEPRECATION")
    private fun isConnectedToSBIDWifi(): Boolean {

        val wifiManager =
            applicationContext.getSystemService(
                Context.WIFI_SERVICE
            ) as android.net.wifi.WifiManager

        if (!wifiManager.isWifiEnabled) {
            android.util.Log.d(
                "SBID_WIFI",
                "Wi-Fi is disabled"
            )
            return false
        }

        val wifiInfo = wifiManager.connectionInfo

        val ssid = wifiInfo.ssid
            ?.removeSurrounding("\"")

        android.util.Log.d(
            "SBID_WIFI",
            "Detected SSID: $ssid"
        )

        return ssid == "SBID"
    }
    private fun validateToken(token: String): String {

        return try {

            val connection =
                URL(validateUrl).openConnection() as HttpURLConnection

            try {

                connection.requestMethod = "POST"

                connection.setRequestProperty(
                    "Content-Type",
                    "application/json"
                )

                connection.connectTimeout = 5000
                connection.readTimeout = 5000
                connection.doOutput = true

                val payload = JSONObject()
                payload.put("token", token)

                OutputStreamWriter(
                    connection.outputStream
                ).use {
                    it.write(payload.toString())
                }

                val responseCode = connection.responseCode

                if (responseCode != HttpURLConnection.HTTP_OK) {
                    "SERVER_UNAVAILABLE"
                } else {

                    val response =
                        connection.inputStream
                            .bufferedReader()
                            .use { it.readText() }

                    val json = JSONObject(response)

                    val valid = json.getBoolean("valid")

                    if (valid) {
                        "VALID"
                    } else {

                        val reason = json.optString("reason", "")

                        if (reason == "disabled") {
                            "DISABLED"
                        } else {
                            "INVALID"
                        }
                    }
                }

            } finally {
                connection.disconnect()
            }

        } catch (e: Exception) {
            "SERVER_UNAVAILABLE"
        }
    }

    private fun sendHeartbeat(
        token: String
    ): Boolean {

        return try {

            val connection =
                URL(heartbeatUrl)
                    .openConnection() as HttpURLConnection

            try {

                connection.requestMethod = "POST"

                connection.setRequestProperty(
                    "Content-Type",
                    "application/json"
                )

                connection.connectTimeout = 5000
                connection.readTimeout = 5000

                connection.doOutput = true

                val payload = JSONObject()

                payload.put(
                    "token",
                    token
                )

                OutputStreamWriter(
                    connection.outputStream
                ).use {
                    it.write(payload.toString())
                }

                val responseCode = connection.responseCode

                if (responseCode != HttpURLConnection.HTTP_OK) {

                    android.util.Log.w(
                        "SBID_HEARTBEAT",
                        "Heartbeat failed: HTTP $responseCode"
                    )

                    false

                } else {

                    val response =
                        connection.inputStream
                            .bufferedReader()
                            .use { it.readText() }

                    val json =
                        JSONObject(response)

                    val success =
                        json.getBoolean("success")

                    val enabled =
                        json.optBoolean("enabled", false)

                    if (success) {

                        val deviceId =
                            json.getInt("device_id")

                        val prefs =
                            getSharedPreferences(
                                "sbid",
                                MODE_PRIVATE
                            )

                        prefs.edit()
                            .putInt(
                                "device_id",
                                deviceId
                            )
                            .apply()

                        android.util.Log.d(
                            "SBID_HEARTBEAT",
                            "Heartbeat OK: device_id=$deviceId, enabled=$enabled"
                        )
                    } else {

                        android.util.Log.w(
                            "SBID_HEARTBEAT",
                            "Heartbeat rejected by server: success=false"
                        )
                    }

                    success && enabled
                }

            } finally {
                connection.disconnect()
            }

        } catch (e: Exception) {

            android.util.Log.e(
                "SBID_HEARTBEAT",
                "Heartbeat error: ${e.javaClass.simpleName}: ${e.message}"
            )

            false
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {

        super.onCreate(savedInstanceState)

        if (
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION),
                1001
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