package com.ridelink.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.ridelink.shared.BluetoothLineSession
import com.ridelink.shared.PacketCodec
import com.ridelink.shared.RideLinkConstants
import com.ridelink.shared.RideLinkPacket
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class CompanionBtService : Service(), LocationListener {

    companion object {
        private const val CHANNEL_ID = "ridelink_companion_bt"
        private const val NOTIF_ID = 2001
        private const val EXTRA_PACKET_JSON = "extra_packet_json"
        private const val EXTRA_RECONNECT = "extra_reconnect"

        @Volatile
        private var activeSession: BluetoothLineSession? = null

        @Volatile
        var currentCallState: String = RideLinkConstants.CALL_IDLE

        @Volatile
        var lastGpsLat: Double? = null

        @Volatile
        var lastGpsLon: Double? = null

        @Volatile
        var lastGpsAccuracy: Float = Float.MAX_VALUE

        @Volatile
        var lastGpsUpdatedMs: Long = 0L

        private val pendingQueue = ConcurrentLinkedQueue<RideLinkPacket>()

        fun ensureStarted(context: Context) {
            val intent = Intent(context, CompanionBtService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun sendPacket(context: Context, packet: RideLinkPacket) {
            val intent = Intent(context, CompanionBtService::class.java).apply {
                putExtra(EXTRA_PACKET_JSON, PacketCodec.encode(packet))
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun connectNow(context: Context) {
            val intent = Intent(context, CompanionBtService::class.java).apply {
                putExtra(EXTRA_RECONNECT, true)
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }

    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null
    private val sendExecutor = Executors.newSingleThreadExecutor()
    private var locationManager: LocationManager? = null
    private var fusedClient: FusedLocationProviderClient? = null
    private var fusedCallback: LocationCallback? = null
    private var gpsSyncActive = false
    private var locationFgsActive = false
    private var telephonyCallback: Any? = null
    @Suppress("DEPRECATION")
    private var legacyPhoneListener: PhoneStateListener? = null
    @Volatile
    private var lastAcceptedLocation: Location? = null
    @Volatile
    private var lastAcceptedWallMs = 0L
    private var lastSavedPrefMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForegroundCompat("Starting Bluetooth link...")
        sendExecutor.execute { OfflineRouter.init(applicationContext) }
        startClientLoop()
        startGpsSync()
        registerCallStateListener()
        CallController.registerAudioMonitor(this) { audioState ->
            if (currentCallState != RideLinkConstants.CALL_IDLE) {
                sendPacket(this, audioState)
            }
        }
    }

    private fun startForegroundCompat(text: String) {
        val notif = buildNotification(text)
        val hasFineLoc = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val types = if (hasFineLoc) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            startForeground(NOTIF_ID, notif, types)
            locationFgsActive = hasFineLoc
        } else {
            startForeground(NOTIF_ID, notif)
            locationFgsActive = hasFineLoc
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!locationFgsActive && ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            startForegroundCompat("Connected to Display")
        }
        if (!gpsSyncActive) {
            startGpsSync()
        }
        val raw = intent?.getStringExtra(EXTRA_PACKET_JSON)
        if (!raw.isNullOrBlank()) {
            val pkt = PacketCodec.decode(raw)
            if (pkt != null) {
                sendExecutor.execute {
                    val sess = activeSession
                    if (sess != null) {
                        try {
                            sess.send(pkt)
                        } catch (_: Exception) {
                            enqueuePacket(pkt)
                        }
                    } else {
                        enqueuePacket(pkt)
                    }
                }
            }
        }
        if (intent?.getBooleanExtra(EXTRA_RECONNECT, false) == true) {
            activeSession?.closeQuietly()
            activeSession = null
        }
        if (!running.get()) {
            startClientLoop()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running.set(false)
        stopGpsSync()
        unregisterCallStateListener()
        CallController.unregisterAudioMonitor(this)
        activeSession?.closeQuietly()
        activeSession = null
        workerThread?.interrupt()
        sendExecutor.shutdownNow()
        super.onDestroy()
    }

    @SuppressLint("MissingPermission")
    private fun startClientLoop() {
        if (!running.compareAndSet(false, true)) return
        workerThread = Thread {
            val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = btManager?.adapter

            while (running.get()) {
                val mac = RideLinkPrefs.getTargetMac(this)
                if (adapter == null || !adapter.isEnabled || mac.isNullOrBlank()) {
                    RideLinkPrefs.setBtStatus(
                        if (mac.isNullOrBlank()) "Select Display unit first" else "Bluetooth OFF"
                    )
                    try {
                        Thread.sleep(2500)
                    } catch (_: InterruptedException) {
                        break
                    }
                    continue
                }

                var socket: BluetoothSocket? = null
                try {
                    RideLinkPrefs.setBtStatus("Connecting to $mac...")
                    updateNotification("Connecting to Display unit...")
                    val device = adapter.getRemoteDevice(mac)
                    socket = device.createRfcommSocketToServiceRecord(RideLinkConstants.SPP_UUID)
                    adapter.cancelDiscovery()
                    socket.connect()

                    val session = BluetoothLineSession(socket)
                    activeSession = session
                    val targetName = RideLinkPrefs.getTargetName(this)
                    RideLinkPrefs.setBtStatus("Connected to $targetName")
                    updateNotification("Connected to $targetName")
                    try {
                        session.send(
                            RideLinkPacket.AutoAnswerSync(RideLinkPrefs.isAutoAnswerEnabled(this))
                        )
                        latestKnownLocation()?.let { loc ->
                            session.send(
                                RideLinkPacket.GpsSync(
                                    lat = loc.latitude,
                                    lon = loc.longitude,
                                    bearing = if (loc.hasBearing()) loc.bearing else 0f,
                                    speedMps = if (loc.hasSpeed()) loc.speed else 0f
                                )
                            )
                        }
                        while (true) {
                            val queued = pendingQueue.poll() ?: break
                            session.send(queued)
                        }
                        syncCurrentCallState(session)
                    } catch (_: Exception) {
                    }

                    session.readLoop { packet ->
                        if (packet is RideLinkPacket.RemoteAction) {
                            handleRemoteAction(packet.action)
                        }
                    }
                } catch (e: Exception) {
                    RideLinkPrefs.setBtStatus("Waiting / Retrying (${e.javaClass.simpleName})")
                    updateNotification("Reconnecting to Display unit...")
                    try {
                        socket?.close()
                    } catch (_: Exception) {
                    }
                    try {
                        Thread.sleep(3000)
                    } catch (_: InterruptedException) {
                        break
                    }
                } finally {
                    activeSession?.closeQuietly()
                    activeSession = null
                }
            }
        }.apply {
            name = "RideLinkBtClient"
            start()
        }
    }

    private fun enqueuePacket(packet: RideLinkPacket) {
        if (packet is RideLinkPacket.SwiggyOrder) {
            pendingQueue.removeAll { it is RideLinkPacket.SwiggyOrder }
        }
        while (pendingQueue.size >= 25) {
            pendingQueue.poll()
        }
        pendingQueue.offer(packet)
    }

    private fun handleRemoteAction(action: String) {
        when (action) {
            RideLinkConstants.ACTION_ANSWER_CALL -> {
                CallController.answerCall(this)
                sendPacket(this, CallController.currentAudioState(this))
            }
            RideLinkConstants.ACTION_END_CALL -> CallController.endCall(this)
            RideLinkConstants.ACTION_TOGGLE_MUTE -> {
                sendPacket(this, CallController.toggleMute(this))
            }
            RideLinkConstants.ACTION_TOGGLE_SPEAKER -> {
                sendPacket(this, CallController.toggleSpeaker(this))
            }
            RideLinkConstants.ACTION_ACCEPT_SWIGGY -> SwiggyActionBridge.triggerAccept(this)
            RideLinkConstants.ACTION_REJECT_SWIGGY -> SwiggyActionBridge.triggerReject(this)
            RideLinkConstants.ACTION_SWIGGY_ADVANCE -> SwiggyActionBridge.triggerAdvance(this)
            RideLinkConstants.ACTION_DISMISS_SWIGGY -> RideLinkPrefs.log("Swiggy card hidden on display")
            RideLinkConstants.ACTION_AUTO_ANSWER_ON -> {
                RideLinkPrefs.setAutoAnswerEnabled(this, true)
                sendPacket(this, RideLinkPacket.AutoAnswerSync(true))
                RideLinkPrefs.log("Auto-answer calls: ON")
            }
            RideLinkConstants.ACTION_AUTO_ANSWER_OFF -> {
                RideLinkPrefs.setAutoAnswerEnabled(this, false)
                sendPacket(this, RideLinkPacket.AutoAnswerSync(false))
                RideLinkPrefs.log("Auto-answer calls: OFF")
            }
            RideLinkConstants.ACTION_PING -> sendExecutor.execute {
                try {
                    activeSession?.send(RideLinkPacket.RemoteAction(RideLinkConstants.ACTION_PONG))
                } catch (_: Exception) {
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startGpsSync() {
        if (gpsSyncActive) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) return

        gpsSyncActive = true
        val client = fusedClient ?: LocationServices.getFusedLocationProviderClient(this).also {
            fusedClient = it
        }
        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                for (loc in result.locations) {
                    onLocationChanged(loc)
                }
            }
        }
        fusedCallback = callback

        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 800L)
            .setMinUpdateIntervalMillis(400L)
            .setMinUpdateDistanceMeters(0f)
            .setMaxUpdateDelayMillis(1000L)
            .setWaitForAccurateLocation(false)
            .build()

        client.requestLocationUpdates(request, callback, Looper.getMainLooper())
            .addOnSuccessListener {
                client.lastLocation.addOnSuccessListener { cached ->
                    if (cached != null && isReasonableInitialFix(cached)) {
                        onLocationChanged(cached)
                    }
                }
            }
            .addOnFailureListener {
                startRawGpsFallback()
            }
    }

    @SuppressLint("MissingPermission")
    private fun startRawGpsFallback() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) return
        val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        locationManager = lm
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 800L, 0f, this)
            }
            latestKnownLocation()?.let { onLocationChanged(it) }
        } catch (_: Exception) {
        }
    }

    private fun isReasonableInitialFix(loc: Location): Boolean {
        val ageMs = System.currentTimeMillis() - loc.time
        val acc = if (loc.hasAccuracy()) loc.accuracy else 999f
        return ageMs in 0..60_000L && acc <= 50f
    }

    @SuppressLint("MissingPermission")
    private fun latestKnownLocation(): Location? {
        val recent = lastAcceptedLocation
        if (recent != null && System.currentTimeMillis() - lastAcceptedWallMs <= 20_000L) {
            return recent
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) return null
        val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        return try {
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.takeIf { isReasonableInitialFix(it) }
        } catch (_: Exception) {
            null
        }
    }

    private fun stopGpsSync() {
        gpsSyncActive = false
        try {
            fusedCallback?.let { fusedClient?.removeLocationUpdates(it) }
        } catch (_: Exception) {
        }
        fusedCallback = null
        try {
            locationManager?.removeUpdates(this)
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerCallStateListener() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED
        ) return
        val tm = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) {
                        handleTelephonyState(state)
                    }
                }
                telephonyCallback = cb
                tm.registerTelephonyCallback(mainExecutor, cb)
            } else {
                @Suppress("DEPRECATION")
                val listener = object : PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                        handleTelephonyState(state)
                    }
                }
                legacyPhoneListener = listener
                @Suppress("DEPRECATION")
                tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
            }
        } catch (_: Exception) {
        }
    }

    private fun unregisterCallStateListener() {
        val tm = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (telephonyCallback as? TelephonyCallback)?.let { tm.unregisterTelephonyCallback(it) }
                telephonyCallback = null
            } else {
                @Suppress("DEPRECATION")
                legacyPhoneListener?.let { tm.listen(it, PhoneStateListener.LISTEN_NONE) }
                legacyPhoneListener = null
            }
        } catch (_: Exception) {
        }
    }

    private fun syncCurrentCallState(session: BluetoothLineSession) {
        val notifEvent = RideLinkNotificationListener.findActiveCallEvent(this)
        if (notifEvent != null) {
            currentCallState = notifEvent.state
            session.send(notifEvent)
            if (notifEvent.state == RideLinkConstants.CALL_OFFHOOK) {
                session.send(CallController.currentAudioState(this))
            }
            return
        }

        val tmState = if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE)
            == PackageManager.PERMISSION_GRANTED
        ) {
            @Suppress("DEPRECATION")
            (getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager)?.callState
                ?: TelephonyManager.CALL_STATE_IDLE
        } else TelephonyManager.CALL_STATE_IDLE

        val mapped = when (tmState) {
            TelephonyManager.CALL_STATE_RINGING -> RideLinkConstants.CALL_RINGING
            TelephonyManager.CALL_STATE_OFFHOOK -> RideLinkConstants.CALL_OFFHOOK
            else -> RideLinkConstants.CALL_IDLE
        }
        currentCallState = mapped
        if (mapped != RideLinkConstants.CALL_IDLE) {
            session.send(
                RideLinkPacket.CallEvent(
                    state = mapped,
                    callerName = if (mapped == RideLinkConstants.CALL_RINGING) "Incoming Call" else "Active Call",
                    callerNumber = ""
                )
            )
            if (mapped == RideLinkConstants.CALL_OFFHOOK) {
                session.send(CallController.currentAudioState(this))
            }
        } else {
            session.send(RideLinkPacket.CallEvent(RideLinkConstants.CALL_IDLE, "", ""))
        }
    }

    private fun handleTelephonyState(state: Int) {
        val mapped = when (state) {
            TelephonyManager.CALL_STATE_RINGING -> RideLinkConstants.CALL_RINGING
            TelephonyManager.CALL_STATE_OFFHOOK -> RideLinkConstants.CALL_OFFHOOK
            else -> RideLinkConstants.CALL_IDLE
        }
        currentCallState = mapped
        if (mapped == RideLinkConstants.CALL_RINGING) {
            CallController.scheduleAutoAnswer(this)
        } else if (mapped == RideLinkConstants.CALL_OFFHOOK) {
            CallController.cancelAutoAnswer()
        } else {
            CallController.clearPendingIntents()
        }
        sendExecutor.execute {
            try {
                activeSession?.send(
                    RideLinkPacket.CallEvent(
                        state = mapped,
                        callerName = if (mapped == RideLinkConstants.CALL_RINGING) "Incoming Call" else "Active Call",
                        callerNumber = ""
                    )
                )
                if (mapped == RideLinkConstants.CALL_OFFHOOK) {
                    activeSession?.send(CallController.currentAudioState(this))
                }
            } catch (_: Exception) {
            }
        }
    }

    override fun onLocationChanged(location: Location) {
        if (location.latitude == 0.0 && location.longitude == 0.0) return

        val now = System.currentTimeMillis()
        val acc = if (location.hasAccuracy()) location.accuracy else 999f
        val prev = lastAcceptedLocation
        val prevAgeMs = now - lastAcceptedWallMs

        if (prev != null) {
            val prevAcc = if (prev.hasAccuracy()) prev.accuracy else 999f
            if (prevAgeMs < 15_000L && prevAcc <= 25f && acc > 35f) {
                return
            }
            val dtSec = ((location.time - prev.time).coerceAtLeast(250L)) / 1000f
            if (dtSec < 10f && acc > prevAcc && prev.distanceTo(location) / dtSec > 75f) {
                return
            }
            if (location.time + 2000L < prev.time) {
                return
            }
        } else if (acc > 80f) {
            return
        }

        lastAcceptedLocation = location
        lastAcceptedWallMs = now
        lastGpsLat = location.latitude
        lastGpsLon = location.longitude
        lastGpsAccuracy = acc
        lastGpsUpdatedMs = now
        if (now - lastSavedPrefMs > 30_000L) {
            lastSavedPrefMs = now
            RideLinkPrefs.saveLastGps(this, location.latitude, location.longitude)
        }

        val sess = activeSession ?: return
        sendExecutor.execute {
            try {
                sess.send(
                    RideLinkPacket.GpsSync(
                        lat = location.latitude,
                        lon = location.longitude,
                        bearing = if (location.hasBearing()) location.bearing else 0f,
                        speedMps = if (location.hasSpeed()) location.speed else 0f
                    )
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "RideLink Companion Bluetooth",
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, CompanionActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("RideLink Companion")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }
}
