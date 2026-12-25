package com.risticn.sbidclient

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

// Shared SBID network code, used by MainActivity and HeartbeatService
object SbidApi {

    private const val BASE_URL = "https://sbid.ristic.org.uk"

    const val REGISTER_URL = "$BASE_URL/api/v1/register"
    private const val VALIDATE_URL = "$BASE_URL/api/v1/validate"
    private const val HEARTBEAT_URL = "$BASE_URL/api/v1/heartbeat"

    @Suppress("DEPRECATION")
    fun isConnectedToSBIDWifi(context: Context): Boolean {

        val wifiManager =
            context.applicationContext.getSystemService(
                Context.WIFI_SERVICE
            ) as android.net.wifi.WifiManager

        if (!wifiManager.isWifiEnabled) {
            Log.d("SBID_WIFI", "Wi-Fi is disabled")
            return false
        }

        val ssid = wifiManager.connectionInfo
            .ssid
            ?.removeSurrounding("\"")

        Log.d("SBID_WIFI", "Detected SSID: $ssid")

        return ssid == "SBID"
    }

    fun validateToken(token: String): String {

        return try {

            val connection =
                URL(VALIDATE_URL).openConnection() as HttpURLConnection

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

                    if (json.getBoolean("valid")) {
                        "VALID"
                    } else if (json.optString("reason", "") == "disabled") {
                        "DISABLED"
                    } else {
                        "INVALID"
                    }
                }

            } finally {
                connection.disconnect()
            }

        } catch (e: Exception) {
            "SERVER_UNAVAILABLE"
        }
    }

    fun sendHeartbeat(
        context: Context,
        token: String,
        nobetRestricted: Boolean? = null,
        nobetRssi: Int? = null
    ): Boolean {

        return try {

            val connection =
                URL(HEARTBEAT_URL).openConnection() as HttpURLConnection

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

                // NOBET Bluetooth status (only sent when known)
                if (nobetRestricted != null) {
                    payload.put("nobet_restricted", nobetRestricted)
                    payload.put("nobet_rssi", nobetRssi ?: JSONObject.NULL)
                }

                OutputStreamWriter(
                    connection.outputStream
                ).use {
                    it.write(payload.toString())
                }

                val responseCode = connection.responseCode

                if (responseCode != HttpURLConnection.HTTP_OK) {

                    Log.w(
                        "SBID_HEARTBEAT",
                        "Heartbeat failed: HTTP $responseCode"
                    )

                    false

                } else {

                    val response =
                        connection.inputStream
                            .bufferedReader()
                            .use { it.readText() }

                    val json = JSONObject(response)

                    val success = json.getBoolean("success")
                    val enabled = json.optBoolean("enabled", false)

                    if (success) {

                        val deviceId = json.getInt("device_id")

                        context.applicationContext
                            .getSharedPreferences("sbid", Context.MODE_PRIVATE)
                            .edit()
                            .putInt("device_id", deviceId)
                            .apply()

                        Log.d(
                            "SBID_HEARTBEAT",
                            "Heartbeat OK: device_id=$deviceId, enabled=$enabled"
                        )
                    } else {

                        Log.w(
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

            Log.e(
                "SBID_HEARTBEAT",
                "Heartbeat error: ${e.javaClass.simpleName}: ${e.message}"
            )

            false
        }
    }
}