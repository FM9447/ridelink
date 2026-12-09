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
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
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

    private lateinit var imgHeroRing: ImageView
    private lateinit var viewStatusDot: View
    private lateinit var txtStatusPill: TextView
    private lateinit var txtBtStatus: TextView
    private lateinit var txtTargetDevice: TextView
    private lateinit var txtLog: TextView
    private lateinit var viewSetupDot: View
    private lateinit var btnFixSetup: Button

    private val uiScope = CoroutineScope(Dispatchers.Main + Job())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_companion)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        imgHeroRing = findViewById(R.id.imgHeroRing)
        viewStatusDot = findViewById(R.id.viewStatusDot)
        txtStatusPill = findViewById(R.id.txtStatusPill)
        txtBtStatus = findViewById(R.id.txtBtStatus)
        txtTargetDevice = findViewById(R.id.txtTargetDevice)
        txtLog = findViewById(R.id.txtLog)
        viewSetupDot = findViewById(R.id.viewSetupDot)
        btnFixSetup = findViewById(R.id.btnFixSetup)

        refreshTargetLabel()

        findViewById<View>(R.id.btnSwitchRole).setOnClickListener {
            RoleSelectorActivity.openForRoleSwitch(this)
        }
        findViewById<View>(R.id.btnOfflineMaps).setOnClickListener {
            startActivity(Intent(this, OfflineMapsActivity::class.java))
        }
        findViewById<View>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        btnFixSetup.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<Button>(R.id.btnPickDevice).setOnClickListener { showDevicePicker() }
        findViewById<Button>(R.id.btnConnect).setOnClickListener {
            CompanionBtService.connectNow(this)
        }

        observeState()
        if (RideLinkPrefs.getTargetMac(this) != null) {
            CompanionBtService.ensureStarted(this)
        }
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshSetupBadge()
        refreshTargetLabel()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshSetupBadge()
        if (RideLinkPrefs.getTargetMac(this) != null) {
            CompanionBtService.ensureStarted(this)
        }
    }

    private fun refreshSetupBadge() {
        val btOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else true
        val callOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
        val locOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val notifOk = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
            ?.contains(packageName) == true
        val accOk = Settings.Secure.getString(contentResolver, "enabled_accessibility_services")
            ?.contains(packageName) == true

        val needsSetup = !(btOk && callOk && locOk && notifOk && accOk)
        viewSetupDot.visibility = if (needsSetup) View.VISIBLE else View.GONE
        btnFixSetup.visibility = if (needsSetup) View.VISIBLE else View.GONE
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
        txtTargetDevice.text = if (mac != null) name else "No display selected"
    }

    private fun observeState() {
        uiScope.launch {
            RideLinkPrefs.btStatus.collectLatest { status ->
                txtBtStatus.text = status
                val connected = status.startsWith("Connected", ignoreCase = true)
                viewStatusDot.setBackgroundResource(
                    if (connected) R.drawable.bg_dot_online else R.drawable.bg_dot_offline
                )
                txtStatusPill.text = if (connected) "Linked" else "Offline"
                txtStatusPill.setTextColor(
                    Color.parseColor(if (connected) "#22C55E" else "#8E95A5")
                )
                imgHeroRing.setBackgroundResource(
                    if (connected) R.drawable.bg_hero_online else R.drawable.bg_hero_offline
                )
                imgHeroRing.setColorFilter(
                    Color.parseColor(if (connected) "#5C6BF2" else "#8E95A5")
                )
            }
        }
        uiScope.launch {
            RideLinkPrefs.lastLog.collectLatest { txtLog.text = it }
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
