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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle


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
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.BLUETOOTH_SCAN
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            permissionsToRequest.add(Manifest.permission.BLUETOOTH_SCAN)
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
                // NOBET BLE proximity restriction
                var nobetRestricted by remember {
                    mutableStateOf(false)
                }


                var isSBIDWifiConnected by remember {
                    mutableStateOf(isConnectedToSBIDWifi())
                }

                // Check Wi-Fi for the button only while the screen is visible
                LaunchedEffect(Unit) {
                    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        while (true) {
                            isSBIDWifiConnected = isConnectedToSBIDWifi()
                            delay(2000)
                        }
                    }
                }
                // Display the status reported by HeartbeatService
                LaunchedEffect(Unit) {
                    SbidStatus.state.collect { state ->
                        statusText = state.text
                        statusColor = Color(state.color)
                        lastHeartbeatTime = state.lastHeartbeat
                        nobetRestricted = state.nobetRestricted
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
                        // Show warning when NOBET restriction is active
                        if (nobetRestricted) {

                            Card(
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(20.dp)
                                ) {
                                    Text(
                                        text = "NOBET RESTRICTION ACTIVE",
                                        style = MaterialTheme.typography.titleLarge,
                                        color = Color.Red
                                    )

                                    Spacer(
                                        modifier = Modifier.height(8.dp)
                                    )

                                    Text(
                                        text = "This device is within the NOBET restricted area.",
                                        fontSize = 16.sp,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }

                            Spacer(
                                modifier = Modifier.height(20.dp)
                            )
                        }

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

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        if (requestCode != 1001) {
            return
        }

        if (
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            android.util.Log.d(
                "SBID_SERVICE",
                "Location permission granted, starting service"
            )

            ContextCompat.startForegroundService(
                this,
                Intent(this, HeartbeatService::class.java)
            )
        } else {
            android.util.Log.w(
                "SBID_SERVICE",
                "Location permission denied, service not started"
            )

            SbidStatus.set(
                "LOCATION PERMISSION REQUIRED\n\n" +
                        "SBID needs location access to check the SBID Wi-Fi network.\n\n" +
                        "Allow it in Settings → Apps → SBIDClient → Permissions.",
                0xFFEF6C00
            )
        }
    }}