package com.ridelink.app

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object RideLinkPrefs {
    const val ROLE_COMPANION = "companion"
    const val ROLE_MAIN = "main"

    private const val PREFS_NAME = "ridelink_prefs"
    private const val KEY_ROLE = "device_role"
    private const val KEY_TARGET_MAC = "target_bt_mac"
    private const val KEY_TARGET_NAME = "target_bt_name"
    private const val KEY_ACCEPT_KEYWORDS = "swiggy_accept_keywords"
    private const val KEY_AUTO_ANSWER = "auto_answer_calls"
    private const val KEY_LAST_LAT = "last_gps_lat"
    private const val KEY_LAST_LON = "last_gps_lon"

    private val _btStatus = MutableStateFlow("Disconnected")
    val btStatus: StateFlow<String> = _btStatus.asStateFlow()

    private val _lastLog = MutableStateFlow("Share Google Maps link to start navigation")
    val lastLog: StateFlow<String> = _lastLog.asStateFlow()

    private val _autoAnswerFlow = MutableStateFlow(false)
    val autoAnswerFlow: StateFlow<Boolean> = _autoAnswerFlow.asStateFlow()

    fun setBtStatus(status: String) {
        _btStatus.value = status
    }

    fun log(msg: String) {
        _lastLog.value = msg
    }

    fun getRole(context: Context): String? =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ROLE, null)

    fun setRole(context: Context, role: String?) {
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        if (role == null) editor.remove(KEY_ROLE) else editor.putString(KEY_ROLE, role)
        editor.apply()
    }

    fun getTargetMac(context: Context): String? =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TARGET_MAC, null)

    fun getTargetName(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TARGET_NAME, null) ?: "Not selected"

    fun setTargetDevice(context: Context, mac: String, name: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TARGET_MAC, mac)
            .putString(KEY_TARGET_NAME, name)
            .apply()
    }

    fun getAcceptKeywords(context: Context): List<String> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ACCEPT_KEYWORDS, "accept,accept order,confirm order") ?: "accept"
        return raw.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
    }

    fun setAcceptKeywords(context: Context, csv: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ACCEPT_KEYWORDS, csv)
            .apply()
    }

    fun isAutoAnswerEnabled(context: Context): Boolean {
        val enabled = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_ANSWER, false)
        _autoAnswerFlow.value = enabled
        return enabled
    }

    fun setAutoAnswerEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_ANSWER, enabled)
            .apply()
        _autoAnswerFlow.value = enabled
    }

    fun saveLastGps(context: Context, lat: Double, lon: Double) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_LAT, lat.toString())
            .putString(KEY_LAST_LON, lon.toString())
            .apply()
    }

    fun getLastGps(context: Context): Pair<Double, Double>? {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lat = sp.getString(KEY_LAST_LAT, null)?.toDoubleOrNull() ?: return null
        val lon = sp.getString(KEY_LAST_LON, null)?.toDoubleOrNull() ?: return null
        return lat to lon
    }
}
