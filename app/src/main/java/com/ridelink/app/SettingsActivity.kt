package com.ridelink.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.ridelink.shared.RideLinkPacket

/** Companion settings: auto-answer, Swiggy keywords, and system permissions. */
class SettingsActivity : AppCompatActivity() {

    private lateinit var switchAutoAnswer: SwitchCompat
    private lateinit var edtKeywords: EditText
    private lateinit var btnSaveKeywords: Button
    private lateinit var btnRuntimePerms: Button
    private lateinit var btnNotifAccess: Button
    private lateinit var btnAccessibility: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        findViewById<Button>(R.id.btnSettingsBack).setOnClickListener { finish() }

        switchAutoAnswer = findViewById(R.id.switchAutoAnswer)
        edtKeywords = findViewById(R.id.edtKeywords)
        btnSaveKeywords = findViewById(R.id.btnSaveKeywords)
        btnRuntimePerms = findViewById(R.id.btnRuntimePerms)
        btnNotifAccess = findViewById(R.id.btnNotifAccess)
        btnAccessibility = findViewById(R.id.btnAccessibility)

        switchAutoAnswer.isChecked = RideLinkPrefs.isAutoAnswerEnabled(this)
        switchAutoAnswer.setOnCheckedChangeListener { _, isChecked ->
            RideLinkPrefs.setAutoAnswerEnabled(this, isChecked)
            CompanionBtService.sendPacket(this, RideLinkPacket.AutoAnswerSync(isChecked))
            RideLinkPrefs.log("Auto-answer calls: ${if (isChecked) "ON" else "OFF"}")
        }

        edtKeywords.setText(RideLinkPrefs.getAcceptKeywords(this).joinToString(", "))
        btnSaveKeywords.setOnClickListener {
            val kw = edtKeywords.text.toString().trim()
            RideLinkPrefs.setAcceptKeywords(this, kw)
            Toast.makeText(this, "Keywords saved", Toast.LENGTH_SHORT).show()
            RideLinkPrefs.log("Swiggy accept keywords updated")
        }

        btnRuntimePerms.setOnClickListener { requestRuntimePermissions() }
        btnNotifAccess.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionStatus()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshPermissionStatus()
        if (RideLinkPrefs.getTargetMac(this) != null) {
            CompanionBtService.ensureStarted(this)
        }
    }

    private fun refreshPermissionStatus() {
        val btOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else true
        val callOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
        val locOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val runtimeOk = btOk && callOk && locOk

        val notifOk = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
            ?.contains(packageName) == true
        val accOk = Settings.Secure.getString(contentResolver, "enabled_accessibility_services")
            ?.contains(packageName) == true

        stylePermButton(btnRuntimePerms, "Bluetooth, calls & location", runtimeOk)
        stylePermButton(btnNotifAccess, "Notification listener", notifOk)
        stylePermButton(btnAccessibility, "Swiggy screen access", accOk)
    }

    private fun stylePermButton(btn: Button, label: String, granted: Boolean) {
        btn.text = if (granted) "$label · Granted" else "Grant $label"
        btn.setBackgroundResource(if (granted) R.drawable.btn_box_outline else R.drawable.btn_box_accent)
        btn.setTextColor(if (granted) Color.parseColor("#8E95A5") else Color.WHITE)
    }

    private fun requestRuntimePermissions() {
        val req = mutableListOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.ANSWER_PHONE_CALLS,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            req += Manifest.permission.BLUETOOTH_CONNECT
            req += Manifest.permission.BLUETOOTH_SCAN
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            req += Manifest.permission.POST_NOTIFICATIONS
        }
        ActivityCompat.requestPermissions(this, req.toTypedArray(), 201)
    }
}
