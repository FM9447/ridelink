package com.ridelink.app

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.ridelink.shared.RideLinkConstants
import com.ridelink.shared.RideLinkPacket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.gestures.MoveGestureDetector
import org.maplibre.android.gestures.RotateGestureDetector
import org.maplibre.android.gestures.ShoveGestureDetector
import org.maplibre.android.gestures.StandardScaleGestureDetector
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

class MainDisplayActivity : AppCompatActivity() {

    private lateinit var mapView: MapView
    private var mapLibreMap: MapLibreMap? = null
    private var mapStyle: Style? = null

    private lateinit var imgManeuverIcon: ImageView
    private lateinit var txtDistance: TextView
    private lateinit var txtStreet: TextView
    private lateinit var txtEta: TextView
    private lateinit var viewBtDot: View

    private lateinit var cardSwiggy: SwipeDismissLayout
    private lateinit var txtSwiggyHeader: TextView
    private lateinit var txtSwiggyRestaurant: TextView
    private lateinit var txtSwiggyDetails: TextView
    private lateinit var btnSwiggyReject: Button
    private lateinit var btnSwiggyAccept: Button

    private lateinit var cardCall: LinearLayout
    private lateinit var txtCallState: TextView
    private lateinit var txtCallerName: TextView
    private lateinit var txtCallerNumber: TextView
    private lateinit var btnAnswer: Button
    private lateinit var btnHangUp: Button

    private lateinit var panelActiveCall: LinearLayout
    private lateinit var txtCallTimer: TextView
    private lateinit var btnCallMute: ImageButton
    private lateinit var btnCallSpeaker: ImageButton
    private lateinit var btnCallEnd: ImageButton
    private lateinit var btnCenter: ImageButton
    private lateinit var imgMapMode: ImageView
    private lateinit var txtMapModeLabel: TextView
    private lateinit var imgAutoAns: ImageView
    private lateinit var txtAutoAnsLabel: TextView
    private lateinit var cardMoreOptions: View
    private lateinit var txtOptNightState: TextView
    private lateinit var imgMoreOptions: ImageView
    private lateinit var txtMoreOptionsLabel: TextView

    private var callStartMs = 0L
    private val timerHandler = Handler(Looper.getMainLooper())
    private val timerRunnable = object : Runnable {
        override fun run() {
            if (callStartMs > 0L) {
                val sec = ((System.currentTimeMillis() - callStartMs) / 1000L).coerceAtLeast(0L)
                txtCallTimer.text = "%02d:%02d".format(sec / 60, sec % 60)
                timerHandler.postDelayed(this, 1000L)
            }
        }
    }

    private var followGps = true
    private var headingUpMode = true
    private var satelliteMode = true
    private var darkMap = false
    private var navModeActive = false
    private var navBearingDeg = 0f
    private var lastTravelBearingDeg: Float? = null
    private var compassAzimuthDeg: Float? = null
    private var lastSpeedMps = 0f
    private var nextTurnDistMeters = Double.MAX_VALUE
    private var manualZoomUntilMs = 0L
    private var lastCompassUiMs = 0L
    private var puckAnimator: ValueAnimator? = null
    private var lastRiderPt: LatLng? = null
    private var lastRawGpsPt: LatLng? = null
    private var renderedPuckPt: LatLng? = null
    private var renderedPuckBearing: Float = 0f
    private var activeRoutePoints: List<LatLng> = emptyList()
    private var pendingRoute: RideLinkPacket.RoutePolyline? = null

    private var sensorManager: SensorManager? = null
    private var rotationSensor: Sensor? = null
    private var accelSensor: Sensor? = null
    private var magSensor: Sensor? = null
    private val lastAccel = FloatArray(3)
    private val lastMag = FloatArray(3)
    private var hasAccel = false
    private var hasMag = false

    private val compassListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val rawAzimuth: Float = when (event.sensor.type) {
                Sensor.TYPE_ROTATION_VECTOR -> {
                    val rotMat = FloatArray(9)
                    SensorManager.getRotationMatrixFromVector(rotMat, event.values)
                    azimuthFromRotationMatrix(rotMat)
                }
                Sensor.TYPE_ACCELEROMETER -> {
                    System.arraycopy(event.values, 0, lastAccel, 0, 3)
                    hasAccel = true
                    if (!hasMag) return
                    val r = FloatArray(9)
                    if (!SensorManager.getRotationMatrix(r, null, lastAccel, lastMag)) return
                    azimuthFromRotationMatrix(r)
                }
                Sensor.TYPE_MAGNETIC_FIELD -> {
                    System.arraycopy(event.values, 0, lastMag, 0, 3)
                    hasMag = true
                    if (!hasAccel) return
                    val r = FloatArray(9)
                    if (!SensorManager.getRotationMatrix(r, null, lastAccel, lastMag)) return
                    azimuthFromRotationMatrix(r)
                }
                else -> return
            }

            val prevCompass = compassAzimuthDeg
            val smoothed = if (prevCompass == null) rawAzimuth else lerpAngleDeg(prevCompass, rawAzimuth, 0.22f)
            compassAzimuthDeg = smoothed

            if (!navModeActive &&
                lastTravelBearingDeg == null &&
                lastSpeedMps < 1.5f &&
                puckAnimator?.isRunning != true &&
                kotlin.math.abs(angleDeltaDeg(navBearingDeg, smoothed)) >= 2.0f
            ) {
                val now = System.currentTimeMillis()
                if (now - lastCompassUiMs >= 75L) {
                    lastCompassUiMs = now
                    navBearingDeg = smoothed
                    val anchor = lastRiderPt ?: renderedPuckPt
                    if (anchor != null) {
                        updatePuckGeoJson(anchor, navBearingDeg)
                        if (followGps && headingUpMode) {
                            val map = mapLibreMap ?: return
                            map.moveCamera(
                                CameraUpdateFactory.newCameraPosition(
                                    buildFollowCamera(anchor, navBearingDeg, map.cameraPosition.zoom)
                                )
                            )
                        }
                    }
                }
            }
        }

        private fun azimuthFromRotationMatrix(rotMat: FloatArray): Float {
            val orient = FloatArray(3)
            SensorManager.getOrientation(rotMat, orient)
            val effectiveOrient = if (kotlin.math.abs(orient[1]) > Math.toRadians(65.0)) {
                val remapped = FloatArray(9)
                SensorManager.remapCoordinateSystem(
                    rotMat,
                    SensorManager.AXIS_X,
                    SensorManager.AXIS_Z,
                    remapped
                )
                FloatArray(3).also { SensorManager.getOrientation(remapped, it) }
            } else {
                orient
            }
            return ((Math.toDegrees(effectiveOrient[0].toDouble()) + 360.0) % 360.0).toFloat()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    companion object {
        private const val NAV_TILT_DEG = 45.0
        private const val NAV_ZOOM_TURN = 18.3
        private const val NAV_ZOOM_SLOW = 17.9
        private const val NAV_ZOOM_CRUISE = 17.6
        private const val NAV_ZOOM_FAST = 16.8
        private const val NAV_ZOOM_HIGHWAY = 16.2
        private const val IDLE_ZOOM = 17.3
        private const val MANUAL_ZOOM_HOLD_MS = 15_000L
        private const val SNAP_TO_ROUTE_MAX_M = 22.0

        private const val SRC_RIDER = "src-rider"
        private const val SRC_ROUTE = "src-route"
        private const val SRC_STOPS = "src-stops"
        private const val SRC_DEST = "src-dest"

        private const val LYR_ROUTE_OUTER = "route-outer-layer"
        private const val LYR_ROUTE_INNER = "route-inner-layer"
        private const val LYR_ROUTE_ARROW = "route-arrow-layer"
        private const val LYR_STOPS = "stops-layer"
        private const val LYR_DEST = "dest-layer"
        private const val LYR_RIDER = "rider-layer"

        private const val IMG_RIDER_PUCK = "img-rider-puck"
        private const val IMG_DEST_PIN = "img-dest-pin"
        private const val IMG_ROUTE_ARROW = "img-route-arrow"
    }

    private val uiScope = CoroutineScope(Dispatchers.Main + Job())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapLibre.getInstance(applicationContext)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main_display)
        enableImmersiveMode()

        bindViews()
        mapView.onCreate(savedInstanceState)
        setupMap()
        initSensors()
        ensurePermissionsAndStartService()
        observeState()
    }

    private fun initSensors() {
        val sm = getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        sensorManager = sm
        rotationSensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (rotationSensor == null) {
            accelSensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            magSensor = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
        }
    }

    override fun onStart() {
        super.onStart()
        mapView.onStart()
    }

    override fun onResume() {
        super.onResume()
        mapView.onResume()
        enableImmersiveMode()
        rotationSensor?.let {
            sensorManager?.registerListener(compassListener, it, SensorManager.SENSOR_DELAY_UI)
        } ?: run {
            accelSensor?.let { sensorManager?.registerListener(compassListener, it, SensorManager.SENSOR_DELAY_UI) }
            magSensor?.let { sensorManager?.registerListener(compassListener, it, SensorManager.SENSOR_DELAY_UI) }
        }
    }

    override fun onPause() {
        super.onPause()
        sensorManager?.unregisterListener(compassListener)
        puckAnimator?.cancel()
        mapView.onPause()
    }

    override fun onStop() {
        super.onStop()
        mapView.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapView.onSaveInstanceState(outState)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        mapView.onLowMemory()
    }

    override fun onDestroy() {
        mapView.onDestroy()
        super.onDestroy()
    }

    private fun bindViews() {
        val root = findViewById<View>(R.id.rootMainContainer)
        val topStack = findViewById<View>(R.id.topStack)
        val bottomStack = findViewById<View>(R.id.bottomStack)
        val bottomEdgePx = resources.getDimensionPixelSize(R.dimen.space_xs)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val cutoutTop = insets.getInsets(WindowInsetsCompat.Type.displayCutout()).top
            topStack.setPadding(0, maxOf(sys.top, cutoutTop), 0, 0)
            (bottomStack.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                // Immersive sticky hides the system nav bar, so keep the dock tight to the bottom edge
                lp.bottomMargin = bottomEdgePx
                bottomStack.layoutParams = lp
            }
            insets
        }

        mapView = findViewById(R.id.mapView)
        imgManeuverIcon = findViewById(R.id.imgManeuverIcon)
        txtDistance = findViewById(R.id.txtDistance)
        txtStreet = findViewById(R.id.txtStreet)
        txtEta = findViewById(R.id.txtEta)
        viewBtDot = findViewById(R.id.viewBtDot)

        cardSwiggy = findViewById(R.id.cardSwiggy)
        txtSwiggyHeader = findViewById(R.id.txtSwiggyHeader)
        txtSwiggyRestaurant = findViewById(R.id.txtSwiggyRestaurant)
        txtSwiggyDetails = findViewById(R.id.txtSwiggyDetails)
        btnSwiggyReject = findViewById(R.id.btnSwiggyReject)
        btnSwiggyAccept = findViewById(R.id.btnSwiggyAccept)

        cardCall = findViewById(R.id.cardCall)
        txtCallState = findViewById(R.id.txtCallState)
        txtCallerName = findViewById(R.id.txtCallerName)
        txtCallerNumber = findViewById(R.id.txtCallerNumber)
        btnAnswer = findViewById(R.id.btnAnswer)
        btnHangUp = findViewById(R.id.btnHangUp)

        panelActiveCall = findViewById(R.id.panelActiveCall)
        txtCallTimer = findViewById(R.id.txtCallTimer)
        btnCallMute = findViewById(R.id.btnCallMute)
        btnCallSpeaker = findViewById(R.id.btnCallSpeaker)
        btnCallEnd = findViewById(R.id.btnCallEnd)

        btnCallMute.setOnClickListener {
            DisplayBtServerService.sendRemoteAction(this, RideLinkConstants.ACTION_TOGGLE_MUTE)
        }
        btnCallSpeaker.setOnClickListener {
            DisplayBtServerService.sendRemoteAction(this, RideLinkConstants.ACTION_TOGGLE_SPEAKER)
        }
        btnCallEnd.setOnClickListener {
            DisplayBtServerService.sendRemoteAction(this, RideLinkConstants.ACTION_END_CALL)
        }

        findViewById<View>(R.id.btnZoomIn).setOnClickListener {
            manualZoomUntilMs = System.currentTimeMillis() + MANUAL_ZOOM_HOLD_MS
            val map = mapLibreMap ?: return@setOnClickListener
            val z = (map.cameraPosition.zoom + 1.0).coerceAtMost(20.0)
            map.animateCamera(CameraUpdateFactory.zoomTo(z), 280)
        }
        findViewById<View>(R.id.btnZoomOut).setOnClickListener {
            manualZoomUntilMs = System.currentTimeMillis() + MANUAL_ZOOM_HOLD_MS
            val map = mapLibreMap ?: return@setOnClickListener
            val z = (map.cameraPosition.zoom - 1.0).coerceAtLeast(3.0)
            map.animateCamera(CameraUpdateFactory.zoomTo(z), 280)
        }

        btnCenter = findViewById(R.id.btnCenter)
        updateCenterButtonUi()
        btnCenter.setOnClickListener {
            val anchor = lastRiderPt ?: renderedPuckPt ?: activeRoutePoints.firstOrNull()
            if (!followGps) {
                followGps = true
                headingUpMode = true
                manualZoomUntilMs = 0L
                if (anchor != null) {
                    navBearingDeg = resolveDirectionGoing(anchor)
                    updatePuckGeoJson(anchor, navBearingDeg)
                }
            } else {
                headingUpMode = !headingUpMode
                manualZoomUntilMs = 0L
                if (headingUpMode && anchor != null) {
                    navBearingDeg = resolveDirectionGoing(anchor)
                    updatePuckGeoJson(anchor, navBearingDeg)
                }
            }
            updateCenterButtonUi()
            if (anchor != null) {
                enterNavFollowView(anchor, setZoom = true, animate = true)
            }
        }

        imgMapMode = findViewById(R.id.imgMapMode)
        txtMapModeLabel = findViewById(R.id.txtMapModeLabel)
        findViewById<View>(R.id.btnDarkMap).setOnClickListener {
            satelliteMode = !satelliteMode
            txtMapModeLabel.text = if (satelliteMode) "Satellite" else "Street"
            imgMapMode.setColorFilter(
                Color.parseColor(if (satelliteMode) "#5C6BF2" else "#F2F4F8")
            )
            applyTileMode()
        }

        imgAutoAns = findViewById(R.id.imgAutoAns)
        txtAutoAnsLabel = findViewById(R.id.txtAutoAnsLabel)
        findViewById<View>(R.id.btnAutoAns).setOnClickListener {
            val next = !DisplayRepository.autoAnswer.value
            DisplayBtServerService.sendRemoteAction(
                this,
                if (next) RideLinkConstants.ACTION_AUTO_ANSWER_ON
                else RideLinkConstants.ACTION_AUTO_ANSWER_OFF
            )
        }

        findViewById<View>(R.id.btnOfflineMaps).setOnClickListener {
            cardMoreOptions.visibility = View.GONE
            updateMoreButtonStyle()
            startActivity(Intent(this, OfflineMapsActivity::class.java))
        }

        cardMoreOptions = findViewById(R.id.cardMoreOptions)
        txtOptNightState = findViewById(R.id.txtOptNightState)
        imgMoreOptions = findViewById(R.id.imgMoreOptions)
        txtMoreOptionsLabel = findViewById(R.id.txtMoreOptionsLabel)

        findViewById<View>(R.id.btnMoreOptions).setOnClickListener {
            showMoreOptionsMenu()
        }
        findViewById<View>(R.id.optNightDim).setOnClickListener {
            darkMap = !darkMap
            applyMapColorFilter()
            updateMoreNightUi()
            cardMoreOptions.visibility = View.GONE
            updateMoreButtonStyle()
        }
        findViewById<View>(R.id.optSwitchRole).setOnClickListener {
            cardMoreOptions.visibility = View.GONE
            updateMoreButtonStyle()
            RoleSelectorActivity.openForRoleSwitch(this)
        }
        updateMoreNightUi()
        updateMoreButtonStyle()

        btnAnswer.setOnClickListener {
            DisplayBtServerService.sendRemoteAction(this, RideLinkConstants.ACTION_ANSWER_CALL)
        }
        btnHangUp.setOnClickListener {
            DisplayBtServerService.sendRemoteAction(this, RideLinkConstants.ACTION_END_CALL)
        }
        btnSwiggyAccept.setOnClickListener {
            val stage = DisplayRepository.swiggyOrder.value?.stage ?: RideLinkConstants.SWIGGY_STAGE_ACCEPT
            val action = if (stage == RideLinkConstants.SWIGGY_STAGE_ACCEPT) {
                RideLinkConstants.ACTION_ACCEPT_SWIGGY
            } else {
                RideLinkConstants.ACTION_SWIGGY_ADVANCE
            }
            DisplayBtServerService.sendRemoteAction(this, action)
        }
        btnSwiggyReject.setOnClickListener {
            val stage = DisplayRepository.swiggyOrder.value?.stage ?: RideLinkConstants.SWIGGY_STAGE_ACCEPT
            val action = if (stage == RideLinkConstants.SWIGGY_STAGE_ACCEPT) {
                RideLinkConstants.ACTION_REJECT_SWIGGY
            } else {
                RideLinkConstants.ACTION_DISMISS_SWIGGY
            }
            DisplayBtServerService.sendRemoteAction(this, action)
            DisplayRepository.dismissSwiggyLocally()
        }
        cardSwiggy.onSwipeDismiss = {
            DisplayBtServerService.sendRemoteAction(this, RideLinkConstants.ACTION_DISMISS_SWIGGY)
            DisplayRepository.dismissSwiggyLocally()
        }
    }

    private fun setupMap() {
        mapView.getMapAsync { map ->
            mapLibreMap = map
            map.uiSettings.apply {
                isCompassEnabled = false
                isLogoEnabled = false
                isAttributionEnabled = false
                isRotateGesturesEnabled = true
                isTiltGesturesEnabled = true
            }
            map.setMinZoomPreference(3.0)
            map.setMaxZoomPreference(20.0)

            map.addOnMoveListener(object : MapLibreMap.OnMoveListener {
                override fun onMoveBegin(detector: MoveGestureDetector) {
                    if (followGps) {
                        followGps = false
                        updateCenterButtonUi()
                    }
                }

                override fun onMove(detector: MoveGestureDetector) = Unit
                override fun onMoveEnd(detector: MoveGestureDetector) = Unit
            })

            map.addOnRotateListener(object : MapLibreMap.OnRotateListener {
                override fun onRotateBegin(detector: RotateGestureDetector) {
                    if (followGps) {
                        followGps = false
                        updateCenterButtonUi()
                    }
                }

                override fun onRotate(detector: RotateGestureDetector) = Unit
                override fun onRotateEnd(detector: RotateGestureDetector) = Unit
            })

            map.addOnShoveListener(object : MapLibreMap.OnShoveListener {
                override fun onShoveBegin(detector: ShoveGestureDetector) {
                    if (followGps) {
                        followGps = false
                        updateCenterButtonUi()
                    }
                }

                override fun onShove(detector: ShoveGestureDetector) = Unit
                override fun onShoveEnd(detector: ShoveGestureDetector) = Unit
            })

            map.addOnScaleListener(object : MapLibreMap.OnScaleListener {
                override fun onScaleBegin(detector: StandardScaleGestureDetector) {
                    manualZoomUntilMs = System.currentTimeMillis() + MANUAL_ZOOM_HOLD_MS
                }

                override fun onScale(detector: StandardScaleGestureDetector) = Unit
                override fun onScaleEnd(detector: StandardScaleGestureDetector) = Unit
            })

            map.addOnMapClickListener {
                if (cardMoreOptions.visibility == View.VISIBLE) {
                    cardMoreOptions.visibility = View.GONE
                    updateMoreButtonStyle()
                    true
                } else {
                    false
                }
            }

            val savedLast = RideLinkPrefs.getLastGps(this)
            val initialPt = savedLast?.let { LatLng(it.first, it.second) } ?: LatLng(20.5937, 78.9629)
            val initialZoom = if (savedLast != null) IDLE_ZOOM else 4.5
            val initialTilt = if (savedLast != null) NAV_TILT_DEG else 0.0

            map.cameraPosition = CameraPosition.Builder()
                .target(initialPt)
                .zoom(initialZoom)
                .tilt(initialTilt)
                .padding(cameraPadding())
                .build()

            val styleUri = MapStyleHelper.mainStyleUri(this)
            map.setStyle(styleUri) { style ->
                mapStyle = style
                initOverlayLayers(style, initialPt)
                applyTileMode()
                applyMapColorFilter()

                pendingRoute?.let {
                    pendingRoute = null
                    drawRoute(it)
                }
                lastRiderPt?.let { anchor ->
                    updatePuckGeoJson(anchor, navBearingDeg)
                    enterNavFollowView(anchor, setZoom = true, animate = false)
                }
            }
        }
    }

    private fun initOverlayLayers(style: Style, initialPt: LatLng) {
        style.addImage(IMG_RIDER_PUCK, createNavArrowBitmap())
        style.addImage(IMG_DEST_PIN, createDestPinBitmap())
        style.addImage(IMG_ROUTE_ARROW, createRouteArrowBitmap())

        style.addSource(GeoJsonSource(SRC_ROUTE))
        style.addSource(GeoJsonSource(SRC_STOPS))
        style.addSource(GeoJsonSource(SRC_DEST))
        style.addSource(
            GeoJsonSource(
                SRC_RIDER,
                Feature.fromGeometry(Point.fromLngLat(initialPt.longitude, initialPt.latitude)).apply {
                    addNumberProperty("bearing", 0f)
                }
            )
        )

        style.addLayer(
            LineLayer(LYR_ROUTE_OUTER, SRC_ROUTE).withProperties(
                PropertyFactory.lineColor(Color.parseColor("#0D47A1")),
                PropertyFactory.lineWidth(22f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
        )
        style.addLayer(
            LineLayer(LYR_ROUTE_INNER, SRC_ROUTE).withProperties(
                PropertyFactory.lineColor(Color.parseColor("#4285F4")),
                PropertyFactory.lineWidth(15f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
        )
        style.addLayer(
            SymbolLayer(LYR_ROUTE_ARROW, SRC_ROUTE).withProperties(
                PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
                PropertyFactory.symbolSpacing(120f),
                PropertyFactory.iconImage(IMG_ROUTE_ARROW),
                PropertyFactory.iconSize(1.3f),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP)
            )
        )
        style.addLayer(
            SymbolLayer(LYR_STOPS, SRC_STOPS).withProperties(
                PropertyFactory.iconImage(Expression.get("icon")),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
        )
        style.addLayer(
            SymbolLayer(LYR_DEST, SRC_DEST).withProperties(
                PropertyFactory.iconImage(IMG_DEST_PIN),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
        )
        style.addLayer(
            SymbolLayer(LYR_RIDER, SRC_RIDER).withProperties(
                PropertyFactory.iconImage(IMG_RIDER_PUCK),
                PropertyFactory.iconSize(1.7f),
                PropertyFactory.iconRotate(Expression.get("bearing")),
                PropertyFactory.iconAnchor(Property.ICON_ANCHOR_CENTER),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
        )
        renderedPuckPt = initialPt
    }

    private fun applyTileMode() {
        val style = mapStyle ?: return
        val satVis = if (satelliteMode) Property.VISIBLE else Property.NONE
        val streetVis = if (satelliteMode) Property.NONE else Property.VISIBLE
        style.getLayer(MapStyleHelper.LYR_SAT)?.setProperties(PropertyFactory.visibility(satVis))
        style.getLayer(MapStyleHelper.LYR_STREET)?.setProperties(PropertyFactory.visibility(streetVis))
    }

    private fun applyMapColorFilter() {
        val style = mapStyle ?: return
        val sat = if (darkMap) -0.85f else 0.0f
        val brightMax = if (darkMap) 0.55f else 1.0f
        for (layerId in listOf(MapStyleHelper.LYR_SAT, MapStyleHelper.LYR_STREET)) {
            style.getLayer(layerId)?.setProperties(
                PropertyFactory.rasterSaturation(sat),
                PropertyFactory.rasterBrightnessMax(brightMax)
            )
        }
    }

    private fun observeState() {
        uiScope.launch {
            DisplayRepository.btStatus.collectLatest { status ->
                viewBtDot.setBackgroundResource(
                    if (status.connected) R.drawable.bg_dot_online else R.drawable.bg_dot_offline
                )
            }
        }

        uiScope.launch {
            DisplayRepository.autoAnswer.collectLatest { enabled ->
                imgAutoAns.setColorFilter(
                    Color.parseColor(if (enabled) "#5C6BF2" else "#8E95A5")
                )
                txtAutoAnsLabel.setTextColor(
                    Color.parseColor(if (enabled) "#F2F4F8" else "#8E95A5")
                )
            }
        }

        uiScope.launch {
            DisplayRepository.navUpdate.collectLatest { nav ->
                txtDistance.text = nav.distance.ifBlank { "--" }
                txtStreet.text = nav.street.removeSuffix(" (Offline road)")
                    .ifBlank { if (nav.active) "Navigating..." else "Ready" }
                updateEtaBadge(nav.eta)
                imgManeuverIcon.setImageResource(maneuverIconRes(nav.maneuver))
            }
        }

        uiScope.launch {
            DisplayRepository.routePolyline.collectLatest { route ->
                if (route != null && route.points.isNotEmpty()) {
                    drawRoute(route)
                }
            }
        }

        uiScope.launch {
            DisplayRepository.gpsSync.collectLatest { sync ->
                if (sync != null) {
                    updateRiderPosition(
                        lat = sync.lat,
                        lon = sync.lon,
                        gpsBearing = sync.bearing,
                        speedMps = sync.speedMps
                    )
                }
            }
        }

        uiScope.launch {
            DisplayRepository.callEvent.collectLatest { call ->
                when (call.state) {
                    RideLinkConstants.CALL_RINGING -> {
                        stopCallTimer()
                        panelActiveCall.visibility = View.GONE
                        cardCall.visibility = View.VISIBLE
                        txtCallState.text = "Incoming call"
                        txtCallerName.text = call.callerName.ifBlank { "Incoming call" }
                        txtCallerNumber.text = call.callerNumber
                        btnAnswer.visibility = View.VISIBLE
                    }
                    RideLinkConstants.CALL_OFFHOOK -> {
                        cardCall.visibility = View.GONE
                        panelActiveCall.visibility = View.VISIBLE
                        startCallTimer()
                    }
                    else -> {
                        stopCallTimer()
                        cardCall.visibility = View.GONE
                        panelActiveCall.visibility = View.GONE
                    }
                }
            }
        }

        uiScope.launch {
            DisplayRepository.callAudioState.collectLatest { audio ->
                btnCallMute.setImageResource(
                    if (audio.muted) R.drawable.ic_mic_off else R.drawable.ic_mic
                )
                btnCallMute.contentDescription =
                    if (audio.muted) "Unmute microphone" else "Mute microphone"
                applyToggleStyle(btnCallMute, audio.muted)

                val route = audio.route
                when (route) {
                    RideLinkConstants.ROUTE_BLUETOOTH -> {
                        btnCallSpeaker.setImageResource(R.drawable.ic_bluetooth)
                        btnCallSpeaker.contentDescription = "Audio via Bluetooth"
                        applyToggleStyle(btnCallSpeaker, true)
                    }
                    RideLinkConstants.ROUTE_SPEAKER -> {
                        btnCallSpeaker.setImageResource(R.drawable.ic_volume)
                        btnCallSpeaker.contentDescription = "Audio via Speaker"
                        applyToggleStyle(btnCallSpeaker, true)
                    }
                    else -> {
                        btnCallSpeaker.setImageResource(R.drawable.ic_phone)
                        btnCallSpeaker.contentDescription = "Audio via Phone"
                        applyToggleStyle(btnCallSpeaker, false)
                    }
                }
            }
        }
        uiScope.launch {
            DisplayRepository.swiggyOrder.collectLatest { order ->
                if (order == null || !order.active) {
                    cardSwiggy.visibility = View.GONE
                    cardSwiggy.resetSwipePosition()
                    return@collectLatest
                }
                cardSwiggy.resetSwipePosition()
                cardSwiggy.visibility = View.VISIBLE
                val isNew = order.stage == RideLinkConstants.SWIGGY_STAGE_ACCEPT
                val stagePretty = order.stage.lowercase().replace('_', ' ')
                    .replaceFirstChar { it.uppercase() }
                txtSwiggyHeader.text = if (isNew) "Order request" else stagePretty
                txtSwiggyRestaurant.text = order.restaurant.ifBlank { "Swiggy order" }
                val parts = listOfNotNull(
                    order.payout.takeIf { it.isNotBlank() },
                    order.distance.takeIf { it.isNotBlank() },
                    order.rawSummary.takeIf { it.isNotBlank() && it != order.restaurant }
                )
                txtSwiggyDetails.text = parts.joinToString(" · ")
                btnSwiggyAccept.text = if (isNew) "Accept order" else stagePretty
                btnSwiggyReject.text = if (isNew) "Reject" else "Hide"
            }
        }
    }

    private fun drawRoute(route: RideLinkPacket.RoutePolyline) {
        val style = mapStyle
        if (style == null) {
            pendingRoute = route
            return
        }

        val geoPoints = route.points.map { LatLng(it.lat, it.lon) }
        activeRoutePoints = geoPoints
        navModeActive = geoPoints.size >= 2

        val linePts = geoPoints.map { Point.fromLngLat(it.longitude, it.latitude) }
        style.getSourceAs<GeoJsonSource>(SRC_ROUTE)?.setGeoJson(
            FeatureCollection.fromFeatures(arrayOf(Feature.fromGeometry(LineString.fromLngLats(linePts))))
        )

        val stopFeatures = route.stops.mapIndexed { idx, stop ->
            val iconId = "stop-${idx + 1}"
            if (style.getImage(iconId) == null) {
                style.addImage(iconId, createStopPinBitmap(idx + 1))
            }
            Feature.fromGeometry(Point.fromLngLat(stop.lon, stop.lat)).apply {
                addStringProperty("icon", iconId)
            }
        }
        style.getSourceAs<GeoJsonSource>(SRC_STOPS)?.setGeoJson(
            FeatureCollection.fromFeatures(stopFeatures)
        )

        val lastPt = geoPoints.last()
        style.getSourceAs<GeoJsonSource>(SRC_DEST)?.setGeoJson(
            FeatureCollection.fromFeatures(
                arrayOf(Feature.fromGeometry(Point.fromLngLat(lastPt.longitude, lastPt.latitude)))
            )
        )

        val anchor = lastRiderPt ?: geoPoints.first()
        if (lastRiderPt == null) {
            lastRiderPt = anchor
        }
        manualZoomUntilMs = 0L
        nextTurnDistMeters = Double.MAX_VALUE
        if (geoPoints.size >= 2) {
            val routeBase = geoPoints.first()
            val headingPt = geoPoints.firstOrNull { distanceMeters(routeBase, it) >= 25.0 } ?: geoPoints[1]
            navBearingDeg = bearingDeg(routeBase, headingPt)
            lastTravelBearingDeg = navBearingDeg
            followGps = true
            headingUpMode = true
            updateCenterButtonUi()
            updatePuckGeoJson(anchor, navBearingDeg)
            updateLiveTurnAndRemaining(anchor, null)
            enterNavFollowView(anchor, setZoom = true, animate = false)
        } else {
            updatePuckGeoJson(anchor, navBearingDeg)
            mapLibreMap?.animateCamera(
                CameraUpdateFactory.newLatLngZoom(lastPt, IDLE_ZOOM),
                500
            )
        }
    }

    private fun showMoreOptionsMenu() {
        val nextVisible = cardMoreOptions.visibility != View.VISIBLE
        if (nextVisible) {
            updateMoreNightUi()
        }
        cardMoreOptions.visibility = if (nextVisible) View.VISIBLE else View.GONE
        updateMoreButtonStyle()
    }

    private fun updateMoreNightUi() {
        txtOptNightState.text = if (darkMap) "On" else "Off"
        txtOptNightState.setTextColor(
            Color.parseColor(if (darkMap) "#5C6BF2" else "#8E95A5")
        )
    }

    private fun updateMoreButtonStyle() {
        val open = ::cardMoreOptions.isInitialized && cardMoreOptions.visibility == View.VISIBLE
        imgMoreOptions.setColorFilter(Color.parseColor(if (open) "#5C6BF2" else "#8E95A5"))
        txtMoreOptionsLabel.setTextColor(Color.parseColor(if (open) "#F2F4F8" else "#8E95A5"))
    }

    private fun startCallTimer() {
        if (callStartMs == 0L) {
            callStartMs = System.currentTimeMillis()
            timerHandler.removeCallbacks(timerRunnable)
            timerHandler.post(timerRunnable)
        }
    }

    private fun stopCallTimer() {
        callStartMs = 0L
        timerHandler.removeCallbacks(timerRunnable)
        txtCallTimer.text = "00:00"
    }

    private fun applyToggleStyle(btn: ImageButton, active: Boolean) {
        btn.setBackgroundResource(if (active) R.drawable.btn_box_accent else R.drawable.btn_box_outline)
        btn.setColorFilter(Color.parseColor("#F2F4F8"))
    }

    private fun createNavArrowBitmap(): Bitmap {
        val size = 240
        val cx = size / 2f
        val cy = size / 2f
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        val conePath = Path().apply {
            moveTo(cx, cy)
            lineTo(cx - 66f, 18f)
            quadTo(cx, 2f, cx + 66f, 18f)
            close()
        }
        p.shader = LinearGradient(
            cx, cy, cx, 10f,
            Color.parseColor("#801A73E8"),
            Color.parseColor("#001A73E8"),
            Shader.TileMode.CLAMP
        )
        c.drawPath(conePath, p)
        p.shader = null

        p.color = Color.parseColor("#441A73E8")
        c.drawCircle(cx, cy, 48f, p)
        p.color = Color.parseColor("#55000000")
        c.drawCircle(cx, cy + 3f, 35f, p)
        p.color = Color.WHITE
        c.drawCircle(cx, cy, 35f, p)

        val arrow = Path().apply {
            moveTo(cx, cy - 21f)
            lineTo(cx + 16f, cy + 16f)
            lineTo(cx, cy + 7f)
            lineTo(cx - 16f, cy + 16f)
            close()
        }
        p.color = Color.parseColor("#1A73E8")
        c.drawPath(arrow, p)
        return bmp
    }

    private fun createRouteArrowBitmap(): Bitmap {
        val size = 44
        val cx = size / 2f
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 5.5f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val chevron = Path().apply {
            moveTo(cx - 6f, cx - 10f)
            lineTo(cx + 7f, cx)
            lineTo(cx - 6f, cx + 10f)
        }
        c.drawPath(chevron, p)
        return bmp
    }

    private fun createDestPinBitmap(): Bitmap {
        val size = 64
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.WHITE
        c.drawCircle(size / 2f, size / 2f, 25f, p)
        p.color = Color.parseColor("#EA4335")
        c.drawCircle(size / 2f, size / 2f, 19f, p)
        p.color = Color.WHITE
        c.drawCircle(size / 2f, size / 2f, 8f, p)
        return bmp
    }

    private fun createStopPinBitmap(number: Int): Bitmap {
        val size = 60
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.BLACK
        c.drawCircle(size / 2f, size / 2f, 23f, p)
        p.color = Color.WHITE
        c.drawCircle(size / 2f, size / 2f, 19f, p)
        p.color = Color.BLACK
        p.textSize = 25f
        p.isFakeBoldText = true
        p.textAlign = Paint.Align.CENTER
        val ty = size / 2f - (p.descent() + p.ascent()) / 2f
        c.drawText(number.toString(), size / 2f, ty, p)
        return bmp
    }

    private fun updateCenterButtonUi() {
        if (!::btnCenter.isInitialized) return
        if (!followGps) {
            btnCenter.setBackgroundResource(R.drawable.bg_squircle_accent)
            btnCenter.setImageResource(R.drawable.ic_gps)
            btnCenter.setColorFilter(Color.WHITE)
        } else {
            btnCenter.setBackgroundResource(R.drawable.bg_squircle_btn)
            btnCenter.setImageResource(if (headingUpMode) R.drawable.ic_navigation else R.drawable.ic_gps)
            btnCenter.setColorFilter(if (headingUpMode) Color.parseColor("#F2F4F8") else Color.parseColor("#8E95A5"))
        }
    }

    private fun computeTargetZoom(speedMps: Float): Double {
        val speedKmh = speedMps * 3.6f
        if (!navModeActive) {
            return when {
                speedKmh > 50f -> 16.4
                speedKmh >= 18f -> IDLE_ZOOM
                else -> 17.6
            }
        }
        if (nextTurnDistMeters <= 130.0) {
            return NAV_ZOOM_TURN
        }
        return when {
            speedKmh > 60f -> NAV_ZOOM_HIGHWAY
            speedKmh > 40f -> NAV_ZOOM_FAST
            speedKmh >= 15f -> NAV_ZOOM_CRUISE
            else -> NAV_ZOOM_SLOW
        }
    }

    private fun cameraPadding(): DoubleArray {
        val h = mapView.height.takeIf { it > 0 }?.toDouble() ?: 2200.0
        return if (headingUpMode) {
            doubleArrayOf(0.0, h * 0.52, 0.0, h * 0.14)
        } else {
            doubleArrayOf(0.0, h * 0.16, 0.0, h * 0.16)
        }
    }

    private fun buildFollowCamera(anchor: LatLng, bearing: Float, zoom: Double): CameraPosition {
        val tilt = if (headingUpMode) NAV_TILT_DEG else 0.0
        val camBearing = if (headingUpMode) bearing.toDouble() else 0.0
        return CameraPosition.Builder()
            .target(anchor)
            .zoom(zoom)
            .bearing(camBearing)
            .tilt(tilt)
            .padding(cameraPadding())
            .build()
    }

    private fun enterNavFollowView(anchor: LatLng, setZoom: Boolean, animate: Boolean = true) {
        val map = mapLibreMap ?: return
        val desiredZoom = if (setZoom || System.currentTimeMillis() >= manualZoomUntilMs) {
            computeTargetZoom(lastSpeedMps)
        } else {
            map.cameraPosition.zoom
        }
        val cam = buildFollowCamera(anchor, navBearingDeg, desiredZoom)
        if (animate) {
            map.animateCamera(CameraUpdateFactory.newCameraPosition(cam), 550)
        } else {
            map.moveCamera(CameraUpdateFactory.newCameraPosition(cam))
        }
    }

    private fun updatePuckGeoJson(pt: LatLng, bearing: Float) {
        renderedPuckPt = pt
        renderedPuckBearing = bearing
        val style = mapStyle ?: return
        style.getSourceAs<GeoJsonSource>(SRC_RIDER)?.setGeoJson(
            Feature.fromGeometry(Point.fromLngLat(pt.longitude, pt.latitude)).apply {
                addNumberProperty("bearing", bearing)
            }
        )
    }

    private fun animatePuckTo(targetPt: LatLng, targetBearing: Float) {
        val startPt = renderedPuckPt ?: targetPt
        val startBearing = renderedPuckBearing
        puckAnimator?.cancel()
        puckAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 550L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                val curLat = startPt.latitude + (targetPt.latitude - startPt.latitude) * t
                val curLon = startPt.longitude + (targetPt.longitude - startPt.longitude) * t
                val curBearing = lerpAngleDeg(startBearing, targetBearing, t)
                updatePuckGeoJson(LatLng(curLat, curLon), curBearing)
            }
            start()
        }
    }

    private data class RouteSnap(
        val point: LatLng,
        val segIndex: Int,
        val distMeters: Double,
        val segBearing: Float
    )

    private fun snapToRoute(pt: LatLng): RouteSnap? {
        if (activeRoutePoints.size < 2) return null
        val cosLat = kotlin.math.cos(Math.toRadians(pt.latitude)).coerceAtLeast(0.1)
        val mPerLat = 111132.92
        val mPerLon = 111412.84 * cosLat

        var bestDist = Double.MAX_VALUE
        var bestPt = pt
        var bestIdx = 0
        var bestBearing = navBearingDeg

        for (i in 0 until activeRoutePoints.lastIndex) {
            val a = activeRoutePoints[i]
            val b = activeRoutePoints[i + 1]
            val ax = (a.longitude - pt.longitude) * mPerLon
            val ay = (a.latitude - pt.latitude) * mPerLat
            val bx = (b.longitude - pt.longitude) * mPerLon
            val by = (b.latitude - pt.latitude) * mPerLat
            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            val projT = if (lenSq > 1e-6) (-(ax * dx + ay * dy) / lenSq).coerceIn(0.0, 1.0) else 0.0
            val px = ax + dx * projT
            val py = ay + dy * projT
            val dist = kotlin.math.hypot(px, py)
            if (dist < bestDist) {
                bestDist = dist
                bestIdx = i
                bestPt = LatLng(
                    a.latitude + (b.latitude - a.latitude) * projT,
                    a.longitude + (b.longitude - a.longitude) * projT
                )
                bestBearing = bearingDeg(a, b)
            }
        }
        return RouteSnap(bestPt, bestIdx, bestDist, bestBearing)
    }

    private fun routeForwardBearing(pt: LatLng, snap: RouteSnap?): Float? {
        if (activeRoutePoints.size < 2) return null
        val startIdx = (snap?.segIndex ?: nearestRouteIndex(pt)).coerceIn(0, activeRoutePoints.lastIndex - 1)
        val basePt = activeRoutePoints[startIdx]
        var aheadPt: LatLng? = null
        var accDist = 0.0
        for (i in startIdx until activeRoutePoints.lastIndex) {
            accDist += distanceMeters(activeRoutePoints[i], activeRoutePoints[i + 1])
            if (accDist >= 25.0) {
                aheadPt = activeRoutePoints[i + 1]
                break
            }
        }
        val targetPt = aheadPt ?: activeRoutePoints[(startIdx + 1).coerceAtMost(activeRoutePoints.lastIndex)]
        return bearingDeg(basePt, targetPt)
    }

    private fun resolveDirectionGoing(pt: LatLng, snap: RouteSnap? = null): Float {
        val effectiveSnap = snap ?: if (navModeActive) snapToRoute(pt) else null
        val travel = lastTravelBearingDeg
        if (lastSpeedMps >= 1.5f && travel != null) {
            if (effectiveSnap != null && effectiveSnap.distMeters <= SNAP_TO_ROUTE_MAX_M) {
                val diff = kotlin.math.abs(angleDeltaDeg(travel, effectiveSnap.segBearing))
                if (diff <= 45f) return lerpAngleDeg(travel, effectiveSnap.segBearing, 0.65f)
            }
            return travel
        }
        if (navModeActive) {
            routeForwardBearing(pt, effectiveSnap)?.let { return it }
        }
        return travel ?: compassAzimuthDeg ?: navBearingDeg
    }

    private fun updateEtaBadge(text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || clean.equals("IDLE", ignoreCase = true) || clean == "--") {
            txtEta.visibility = View.GONE
        } else {
            txtEta.text = clean
            txtEta.visibility = View.VISIBLE
        }
    }

    private fun updateRiderPosition(
        lat: Double,
        lon: Double,
        gpsBearing: Float,
        speedMps: Float
    ) {
        val rawPt = LatLng(lat, lon)
        val prevRaw = lastRawGpsPt
        lastRawGpsPt = rawPt
        lastSpeedMps = speedMps
        RideLinkPrefs.saveLastGps(this, lat, lon)

        val snap = if (navModeActive) snapToRoute(rawPt) else null
        val displayPt = if (snap != null && snap.distMeters <= SNAP_TO_ROUTE_MAX_M) {
            snap.point
        } else {
            rawPt
        }

        val hasMovingDisplacement = prevRaw != null && distanceMeters(prevRaw, rawPt) >= 4.0
        val velocityBearing: Float? = when {
            speedMps >= 1.5f && gpsBearing > 0f -> gpsBearing
            speedMps >= 1.5f && hasMovingDisplacement -> bearingDeg(prevRaw!!, rawPt)
            hasMovingDisplacement && speedMps <= 0f -> bearingDeg(prevRaw!!, rawPt)
            else -> null
        }
        if (velocityBearing != null) {
            lastTravelBearingDeg = velocityBearing
        }

        val targetBearing = resolveDirectionGoing(displayPt, snap)
        navBearingDeg = if (velocityBearing == null && navModeActive) {
            targetBearing
        } else {
            lerpAngleDeg(navBearingDeg, targetBearing, 0.65f)
        }

        lastRiderPt = displayPt

        if (navModeActive && activeRoutePoints.size >= 2) {
            updateLiveTurnAndRemaining(displayPt, snap)
        } else {
            nextTurnDistMeters = Double.MAX_VALUE
        }

        animatePuckTo(displayPt, navBearingDeg)
        if (followGps) {
            enterNavFollowView(displayPt, setZoom = false, animate = true)
        }
    }

    private fun distanceMeters(a: LatLng, b: LatLng): Double {
        val out = FloatArray(1)
        Location.distanceBetween(a.latitude, a.longitude, b.latitude, b.longitude, out)
        return out[0].toDouble()
    }

    private fun bearingDeg(a: LatLng, b: LatLng): Float {
        val out = FloatArray(2)
        Location.distanceBetween(a.latitude, a.longitude, b.latitude, b.longitude, out)
        return ((out[1] + 360f) % 360f)
    }

    private fun angleDeltaDeg(fromDeg: Float, toDeg: Float): Float {
        var d = (toDeg - fromDeg) % 360f
        if (d > 180f) d -= 360f
        if (d < -180f) d += 360f
        return d
    }

    private fun lerpAngleDeg(fromDeg: Float, toDeg: Float, t: Float): Float {
        return (fromDeg + angleDeltaDeg(fromDeg, toDeg) * t + 360f) % 360f
    }

    private fun nearestRouteIndex(pt: LatLng): Int {
        var bestIdx = 0
        var bestDist = Double.MAX_VALUE
        for (i in activeRoutePoints.indices) {
            val d = distanceMeters(pt, activeRoutePoints[i])
            if (d < bestDist) {
                bestDist = d
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun updateLiveTurnAndRemaining(pt: LatLng, snap: RouteSnap?) {
        val idx = snap?.segIndex ?: nearestRouteIndex(pt)
        val distToNearest = snap?.distMeters ?: distanceMeters(pt, activeRoutePoints[idx])
        if (distToNearest > 250.0) {
            nextTurnDistMeters = Double.MAX_VALUE
            return
        }
        var remMeters = if (idx < activeRoutePoints.lastIndex) {
            distanceMeters(pt, activeRoutePoints[idx + 1])
        } else {
            distanceMeters(pt, activeRoutePoints[idx])
        }
        for (i in idx + 1 until activeRoutePoints.lastIndex) {
            remMeters += distanceMeters(activeRoutePoints[i], activeRoutePoints[i + 1])
        }
        if (remMeters <= 40.0) {
            nextTurnDistMeters = remMeters
            imgManeuverIcon.setImageResource(R.drawable.ic_flag)
            txtDistance.text = "Arrived"
            updateEtaBadge("0 min · 0 m")
            return
        }
        if (idx >= 1) {
            val speedForEtaKmh = if (lastSpeedMps >= 3.0f) (lastSpeedMps * 3.6).coerceIn(15.0, 65.0) else 34.0
            val estMin = ((remMeters / 1000.0) / speedForEtaKmh * 60.0).toInt().coerceAtLeast(1)
            val distStr = if (remMeters >= 1000.0) "${"%.1f".format(remMeters / 1000.0)} km" else "${remMeters.toInt()} m"
            updateEtaBadge("$estMin min · $distStr")
        }

        var ahead = if (idx < activeRoutePoints.lastIndex) {
            distanceMeters(pt, activeRoutePoints[idx + 1])
        } else return
        val b0 = bearingDeg(activeRoutePoints[idx], activeRoutePoints[idx + 1]).toDouble()
        for (i in idx + 1 until activeRoutePoints.lastIndex) {
            ahead += distanceMeters(activeRoutePoints[i - 1], activeRoutePoints[i])
            val b1 = bearingDeg(activeRoutePoints[i], activeRoutePoints[i + 1]).toDouble()
            var delta = (b1 - b0) % 360.0
            if (delta > 180.0) delta -= 360.0
            if (delta < -180.0) delta += 360.0
            if (ahead >= 25.0 && kotlin.math.abs(delta) >= 35.0) {
                nextTurnDistMeters = ahead
                if (idx >= 1) {
                    imgManeuverIcon.setImageResource(
                        when {
                            kotlin.math.abs(delta) >= 145.0 -> R.drawable.ic_arrow_uturn
                            delta < 0.0 -> R.drawable.ic_arrow_left
                            else -> R.drawable.ic_arrow_right
                        }
                    )
                    txtDistance.text = if (ahead >= 1000.0) "${"%.1f".format(ahead / 1000.0)} km" else "${ahead.toInt()} m"
                }
                return
            }
        }
        nextTurnDistMeters = remMeters
    }

    private fun maneuverIconRes(raw: String): Int {
        val m = raw.lowercase()
        return when {
            "left" in m && "u-turn" !in m -> R.drawable.ic_arrow_left
            "right" in m && "u-turn" !in m -> R.drawable.ic_arrow_right
            "u-turn" in m || "uturn" in m -> R.drawable.ic_arrow_uturn
            "roundabout" in m || "rotary" in m -> R.drawable.ic_roundabout
            "arrive" in m || "destination" in m -> R.drawable.ic_flag
            else -> R.drawable.ic_arrow_up
        }
    }

    private fun ensurePermissionsAndStartService() {
        val needed = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            needed += Manifest.permission.BLUETOOTH_CONNECT
            needed += Manifest.permission.BLUETOOTH_SCAN
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }

        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 101)
        } else {
            startBtServer()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        startBtServer()
    }

    private fun startBtServer() {
        val intent = Intent(this, DisplayBtServerService::class.java)
        ContextCompat.startForegroundService(this, intent)
    }

    @Suppress("DEPRECATION")
    private fun enableImmersiveMode() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
    }
}
