package com.ridelink.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.ridelink.shared.LatLon
import com.ridelink.shared.RideLinkPacket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

class CompanionActivity : AppCompatActivity() {

    private lateinit var txtStatusPill: TextView
    private lateinit var txtBtStatus: TextView
    private lateinit var txtTargetDevice: TextView
    private lateinit var txtLog: TextView

    private lateinit var cardPermissions: LinearLayout
    private lateinit var btnRuntimePerms: Button
    private lateinit var btnNotifAccess: Button
    private lateinit var btnAccessibility: Button
    private lateinit var switchAutoAnswer: SwitchCompat
    private lateinit var edtKeywords: EditText
    private lateinit var btnSaveKeywords: Button

    private val uiScope = CoroutineScope(Dispatchers.Main + Job())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_companion)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        txtStatusPill = findViewById(R.id.txtStatusPill)
        txtBtStatus = findViewById(R.id.txtBtStatus)
        txtTargetDevice = findViewById(R.id.txtTargetDevice)
        txtLog = findViewById(R.id.txtLog)
        switchAutoAnswer = findViewById(R.id.switchAutoAnswer)
        edtKeywords = findViewById(R.id.edtKeywords)
        btnSaveKeywords = findViewById(R.id.btnSaveKeywords)

        cardPermissions = findViewById(R.id.cardPermissions)
        btnRuntimePerms = findViewById(R.id.btnRuntimePerms)
        btnNotifAccess = findViewById(R.id.btnNotifAccess)
        btnAccessibility = findViewById(R.id.btnAccessibility)

        switchAutoAnswer.isChecked = RideLinkPrefs.isAutoAnswerEnabled(this)
        switchAutoAnswer.setOnCheckedChangeListener { _, isChecked ->
            RideLinkPrefs.setAutoAnswerEnabled(this, isChecked)
            CompanionBtService.sendPacket(this, RideLinkPacket.AutoAnswerSync(isChecked))
            RideLinkPrefs.log("Auto-answer all calls: ${if (isChecked) "ON" else "OFF"}")
        }
        edtKeywords.setText(RideLinkPrefs.getAcceptKeywords(this).joinToString(", "))
        btnSaveKeywords.setOnClickListener {
            val kw = edtKeywords.text.toString().trim()
            RideLinkPrefs.setAcceptKeywords(this, kw)
            Toast.makeText(this, "Swiggy keywords saved", Toast.LENGTH_SHORT).show()
            RideLinkPrefs.log("Swiggy accept keywords updated: $kw")
        }
        refreshTargetLabel()

        findViewById<Button>(R.id.btnSwitchRole).setOnClickListener {
            RoleSelectorActivity.openForRoleSwitch(this)
        }
        findViewById<Button>(R.id.btnPickDevice).setOnClickListener { showDevicePicker() }
        findViewById<Button>(R.id.btnConnect).setOnClickListener {
            CompanionBtService.connectNow(this)
        }
        findViewById<Button>(R.id.btnOfflineMaps).setOnClickListener {
            startActivity(Intent(this, OfflineMapsActivity::class.java))
        }
        btnRuntimePerms.setOnClickListener { requestRuntimePermissions() }
        btnNotifAccess.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        observeState()
        if (RideLinkPrefs.getTargetMac(this) != null) {
            CompanionBtService.ensureStarted(this)
        }
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionVisibility()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshPermissionVisibility()
        if (RideLinkPrefs.getTargetMac(this) != null) {
            CompanionBtService.ensureStarted(this)
        }
    }

    private fun refreshPermissionVisibility() {
        val btOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else true
        val callOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
        val locOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val runtimeAllOk = btOk && callOk && locOk

        val notifEnabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
            ?.contains(packageName) == true
        val accEnabled = Settings.Secure.getString(contentResolver, "enabled_accessibility_services")
            ?.contains(packageName) == true

        btnRuntimePerms.visibility = if (runtimeAllOk) View.GONE else View.VISIBLE
        btnNotifAccess.visibility = if (notifEnabled) View.GONE else View.VISIBLE
        btnAccessibility.visibility = if (accEnabled) View.GONE else View.VISIBLE
        cardPermissions.visibility = if (runtimeAllOk && notifEnabled && accEnabled) View.GONE else View.VISIBLE
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent) {
        val sharedText = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        } ?: return

        startNavigationFromSharedLink(sharedText)
    }

    private fun startNavigationFromSharedLink(rawInput: String) {
        if (rawInput.isBlank()) return
        val forceOffline = rawInput.trim().startsWith("offline:", ignoreCase = true)
        RideLinkPrefs.log("Starting navigation from link...")

        uiScope.launch {
            val plan = withContext(Dispatchers.IO) {
                OfflineRouter.init(applicationContext)
                RouteFetcher.resolveRoutePlan(rawInput)
            }
            if (plan == null) {
                RideLinkPrefs.log("Could not resolve destination from link")
                Toast.makeText(
                    this@CompanionActivity,
                    "Could not resolve Google Maps destination",
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }

            val gpsStart = getLiveGpsPoint()
            if (gpsStart == null) {
                RideLinkPrefs.log("Waiting for GPS lock on phone")
                Toast.makeText(
                    this@CompanionActivity,
                    "Enable GPS on phone to start navigation",
                    Toast.LENGTH_LONG
                ).show()
                return@launch
            }

            val route = withContext(Dispatchers.IO) {
                RouteFetcher.fetchMultiStopRoute(gpsStart, plan, forceOffline = forceOffline)
            }

            CompanionBtService.sendPacket(
                this@CompanionActivity,
                RideLinkPacket.RoutePolyline(
                    destLabel = plan.displayLabel,
                    points = route.points,
                    stops = plan.intermediateStops
                )
            )
            CompanionBtService.sendPacket(
                this@CompanionActivity,
                RideLinkPacket.NavUpdate(
                    active = true,
                    maneuver = route.maneuver,
                    distance = route.distanceText,
                    street = route.streetText,
                    eta = route.etaText,
                    destLat = plan.finalDest.coords.lat,
                    destLon = plan.finalDest.coords.lon
                )
            )
            RideLinkPrefs.log("Navigating -> ${plan.displayLabel} (${route.points.size} pts)")
            Toast.makeText(
                this@CompanionActivity,
                "Navigating -> ${plan.displayLabel}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun getLiveGpsPoint(): LatLon? {
        val svcLat = CompanionBtService.lastGpsLat
        val svcLon = CompanionBtService.lastGpsLon
        val svcAgeMs = System.currentTimeMillis() - CompanionBtService.lastGpsUpdatedMs
        if (svcLat != null && svcLon != null && svcAgeMs in 0..15_000L && CompanionBtService.lastGpsAccuracy <= 40f) {
            return LatLon(svcLat, svcLon)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }

        val fusedClient = LocationServices.getFusedLocationProviderClient(this)
        val fusedFresh: Location? = withTimeoutOrNull(4000L) {
            suspendCancellableCoroutine { cont ->
                val cts = CancellationTokenSource()
                cont.invokeOnCancellation { cts.cancel() }
                fusedClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.token)
                    .addOnSuccessListener { loc ->
                        if (cont.isActive) cont.resume(loc)
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(null)
                    }
            }
        }
        if (fusedFresh != null) {
            return LatLon(fusedFresh.latitude, fusedFresh.longitude)
        }

        val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val cached = try {
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
        } catch (_: Exception) {
            null
        }
        val cacheAge = cached?.let { System.currentTimeMillis() - it.time } ?: Long.MAX_VALUE
        if (cached != null && cacheAge in 0..60_000L && (!cached.hasAccuracy() || cached.accuracy <= 50f)) {
            return LatLon(cached.latitude, cached.longitude)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            val fresh: Location? = withTimeoutOrNull(3500L) {
                suspendCancellableCoroutine { cont ->
                    val signal = CancellationSignal()
                    cont.invokeOnCancellation { signal.cancel() }
                    lm.getCurrentLocation(LocationManager.GPS_PROVIDER, signal, mainExecutor) { loc ->
                        if (cont.isActive) cont.resume(loc)
                    }
                }
            }
            if (fresh != null) return LatLon(fresh.latitude, fresh.longitude)
        }
        return svcLat?.let { lat -> svcLon?.let { lon -> LatLon(lat, lon) } }
    }

    @SuppressLint("MissingPermission")
    private fun showDevicePicker() {
        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            Toast.makeText(this, "Enable Bluetooth first", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestRuntimePermissions()
            return
        }

        val paired = adapter.bondedDevices?.toList().orEmpty()
        if (paired.isEmpty()) {
            Toast.makeText(this, "Pair your Display device in Bluetooth Settings first", Toast.LENGTH_LONG).show()
            return
        }

        val labels = paired.map { "${it.name ?: "Device"} (${it.address})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Select Display Device")
            .setItems(labels) { _, idx ->
                val chosen = paired[idx]
                RideLinkPrefs.setTargetDevice(this, chosen.address, chosen.name ?: chosen.address)
                refreshTargetLabel()
                CompanionBtService.ensureStarted(this)
                CompanionBtService.connectNow(this)
            }
            .show()
    }

    private fun refreshTargetLabel() {
        val mac = RideLinkPrefs.getTargetMac(this)
        val name = RideLinkPrefs.getTargetName(this)
        txtTargetDevice.text = if (mac != null) "$name · $mac" else "Not selected"
    }

    private fun observeState() {
        uiScope.launch {
            RideLinkPrefs.btStatus.collectLatest { status ->
                txtBtStatus.text = status
                val connected = status.startsWith("Connected", ignoreCase = true)
                txtStatusPill.text = if (connected) "Linked" else "Offline"
                txtStatusPill.setBackgroundResource(
                    if (connected) R.drawable.btn_box_accent else R.drawable.btn_box_outline
                )
                txtStatusPill.setTextColor(
                    if (connected) Color.WHITE else Color.parseColor("#8E95A5")
                )
            }
        }
        uiScope.launch {
            RideLinkPrefs.lastLog.collectLatest { txtLog.text = it }
        }
        uiScope.launch {
            RideLinkPrefs.autoAnswerFlow.collectLatest { enabled ->
                if (switchAutoAnswer.isChecked != enabled) {
                    switchAutoAnswer.isChecked = enabled
                }
            }
        }
    }

    private fun requestRuntimePermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ANSWER_PHONE_CALLS,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms += Manifest.permission.BLUETOOTH_CONNECT
            perms += Manifest.permission.BLUETOOTH_SCAN
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms += Manifest.permission.POST_NOTIFICATIONS
        }
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), 202)
    }
}
