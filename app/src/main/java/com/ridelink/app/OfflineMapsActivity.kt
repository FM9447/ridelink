package com.ridelink.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Polygon
import org.maplibre.geojson.Point
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.cos
import kotlin.math.sin

class OfflineMapsActivity : AppCompatActivity() {

    private lateinit var tabByLocation: Button
    private lateinit var tabByState: Button
    private lateinit var tabSaved: Button

    private lateinit var panelLocation: LinearLayout
    private lateinit var panelStates: LinearLayout
    private lateinit var panelSaved: LinearLayout

    private lateinit var edtSearchLocation: EditText
    private lateinit var txtSelectedLocation: TextView
    private lateinit var txtLocationEstimate: TextView
    private lateinit var chkIncludeRouting: CheckBox
    private lateinit var mapPicker: MapView

    private lateinit var edtStateFilter: EditText
    private lateinit var txtStateEstimate: TextView
    private lateinit var listStatesContainer: LinearLayout

    private lateinit var panelDownloadProgress: LinearLayout
    private lateinit var txtDownloadStatus: TextView
    private lateinit var progressDownload: ProgressBar

    private var pickerMap: MapLibreMap? = null
    private var pickerStyle: Style? = null
    private var selectedLat: Double = 20.5937
    private var selectedLon: Double = 78.9629
    private var selectedName: String = "India Center"
    private var hasPickedPoint: Boolean = false
    private var radiusKm: Double = 15.0
    private var tileKind: MapStyleHelper.TileKind = MapStyleHelper.TileKind.SATELLITE

    private val selectedStates = linkedSetOf<RegionPreset>()
    private val uiScope = CoroutineScope(Dispatchers.Main + Job())
    private val downloadCancelled = AtomicBoolean(false)
    @Volatile
    private var activeOfflineRegion: OfflineRegion? = null

    private lateinit var radButtons: Map<Double, Button>
    private lateinit var layerButtons: Map<MapStyleHelper.TileKind, Button>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapLibre.getInstance(applicationContext)
        OfflineManager.getInstance(applicationContext).setOfflineMapboxTileCountLimit(250_000L)

        setContentView(R.layout.activity_offline_maps)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        bindViews()
        mapPicker.onCreate(savedInstanceState)
        initInitialLocation()
        setupPickerMap()
        renderStatesList("")
        updateLocationEstimate()
        updateStateEstimate()
    }

    private fun bindViews() {
        findViewById<Button>(R.id.btnOfflineBack).setOnClickListener { finish() }

        tabByLocation = findViewById(R.id.tabByLocation)
        tabByState = findViewById(R.id.tabByState)
        tabSaved = findViewById(R.id.tabSaved)

        panelLocation = findViewById(R.id.panelLocation)
        panelStates = findViewById(R.id.panelStates)
        panelSaved = findViewById(R.id.panelSaved)

        edtSearchLocation = findViewById(R.id.edtSearchLocation)
        txtSelectedLocation = findViewById(R.id.txtSelectedLocation)
        txtLocationEstimate = findViewById(R.id.txtLocationEstimate)
        chkIncludeRouting = findViewById(R.id.chkIncludeRouting)
        mapPicker = findViewById(R.id.mapPicker)

        edtStateFilter = findViewById(R.id.edtStateFilter)
        txtStateEstimate = findViewById(R.id.txtStateEstimate)
        listStatesContainer = findViewById(R.id.listStatesContainer)

        panelDownloadProgress = findViewById(R.id.panelDownloadProgress)
        txtDownloadStatus = findViewById(R.id.txtDownloadStatus)
        progressDownload = findViewById(R.id.progressDownload)

        tabByLocation.setOnClickListener { showTab(0) }
        tabByState.setOnClickListener { showTab(1) }
        tabSaved.setOnClickListener {
            showTab(2)
            refreshSavedList()
        }

        radButtons = mapOf(
            5.0 to findViewById(R.id.btnRad5),
            15.0 to findViewById(R.id.btnRad15),
            30.0 to findViewById(R.id.btnRad30),
            50.0 to findViewById(R.id.btnRad50),
            80.0 to findViewById(R.id.btnRad80)
        )
        radButtons.forEach { (km, btn) ->
            btn.setOnClickListener {
                radiusKm = km
                refreshRadiusButtons()
                updatePickerOverlay()
                updateLocationEstimate()
            }
        }

        layerButtons = mapOf(
            MapStyleHelper.TileKind.SATELLITE to findViewById(R.id.btnLayerSat),
            MapStyleHelper.TileKind.STREET to findViewById(R.id.btnLayerStreet),
            MapStyleHelper.TileKind.BOTH to findViewById(R.id.btnLayerBoth)
        )
        layerButtons.forEach { (kind, btn) ->
            btn.setOnClickListener {
                tileKind = kind
                refreshLayerButtons()
                updateLocationEstimate()
            }
        }

        chkIncludeRouting.setOnCheckedChangeListener { _, _ -> updateLocationEstimate() }

        findViewById<Button>(R.id.btnSearchLocation).setOnClickListener { searchLocationInput() }
        findViewById<Button>(R.id.btnUseCurrentGps).setOnClickListener { fetchCurrentGpsLocation() }
        findViewById<Button>(R.id.btnDownloadLocation).setOnClickListener { startLocationDownload() }
        findViewById<Button>(R.id.btnDownloadStates).setOnClickListener { startStatesDownload() }
        findViewById<Button>(R.id.btnCancelDownload).setOnClickListener { cancelActiveDownload() }

        edtStateFilter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderStatesList(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    private fun showTab(index: Int) {
        panelLocation.visibility = if (index == 0) View.VISIBLE else View.GONE
        panelStates.visibility = if (index == 1) View.VISIBLE else View.GONE
        panelSaved.visibility = if (index == 2) View.VISIBLE else View.GONE

        val tabs = listOf(tabByLocation, tabByState, tabSaved)
        tabs.forEachIndexed { idx, btn ->
            val active = idx == index
            btn.setBackgroundResource(if (active) R.drawable.btn_box_solid else android.R.color.transparent)
            btn.setTextColor(Color.parseColor(if (active) "#0B0C10" else "#8E95A5"))
        }
    }

    private fun refreshRadiusButtons() {
        radButtons.forEach { (km, btn) ->
            val active = km == radiusKm
            btn.setBackgroundResource(if (active) R.drawable.btn_box_solid else R.drawable.btn_box_outline)
            btn.setTextColor(Color.parseColor(if (active) "#0B0C10" else "#F2F4F8"))
        }
    }

    private fun refreshLayerButtons() {
        layerButtons.forEach { (kind, btn) ->
            val active = kind == tileKind
            btn.setBackgroundResource(if (active) R.drawable.btn_box_solid else R.drawable.btn_box_outline)
            btn.setTextColor(Color.parseColor(if (active) "#0B0C10" else "#F2F4F8"))
        }
    }

    private fun initInitialLocation() {
        val svcLat = CompanionBtService.lastGpsLat
        val svcLon = CompanionBtService.lastGpsLon
        val pref = RideLinkPrefs.getLastGps(this)
        when {
            svcLat != null && svcLon != null -> {
                selectedLat = svcLat
                selectedLon = svcLon
                selectedName = "Current GPS"
                hasPickedPoint = true
            }
            pref != null -> {
                selectedLat = pref.first
                selectedLon = pref.second
                selectedName = "Last Known GPS"
                hasPickedPoint = true
            }
        }
        updateSelectedLocationLabel()
    }

    private fun updateSelectedLocationLabel() {
        txtSelectedLocation.text = if (hasPickedPoint) {
            "$selectedName (${"%.4f".format(selectedLat)}, ${"%.4f".format(selectedLon)})"
        } else {
            "Tap map, press GPS, or search a city above"
        }
    }

    private fun setupPickerMap() {
        mapPicker.getMapAsync { map ->
            pickerMap = map
            map.uiSettings.apply {
                isCompassEnabled = false
                isLogoEnabled = false
                isAttributionEnabled = false
            }
            val startZoom = if (hasPickedPoint) 10.5 else 4.0
            map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(selectedLat, selectedLon), startZoom))
            map.setStyle(MapStyleHelper.mainStyleUri(this)) { style ->
                pickerStyle = style
                style.addSource(GeoJsonSource("picker-circle"))
                style.addSource(GeoJsonSource("picker-pin"))
                style.addLayer(
                    FillLayer("picker-circle-fill", "picker-circle").withProperties(
                        PropertyFactory.fillColor(Color.parseColor("#334285F4"))
                    )
                )
                style.addLayer(
                    LineLayer("picker-circle-line", "picker-circle").withProperties(
                        PropertyFactory.lineColor(Color.parseColor("#4285F4")),
                        PropertyFactory.lineWidth(2.5f)
                    )
                )
                style.addLayer(
                    CircleLayer("picker-pin-layer", "picker-pin").withProperties(
                        PropertyFactory.circleRadius(8f),
                        PropertyFactory.circleColor(Color.parseColor("#EA4335")),
                        PropertyFactory.circleStrokeColor(Color.WHITE),
                        PropertyFactory.circleStrokeWidth(2.5f)
                    )
                )
                if (hasPickedPoint) updatePickerOverlay()
            }

            map.addOnMapClickListener { point ->
                selectedLat = point.latitude
                selectedLon = point.longitude
                selectedName = "Custom Map Point"
                hasPickedPoint = true
                updateSelectedLocationLabel()
                updatePickerOverlay()
                updateLocationEstimate()
                true
            }
        }
    }

    private fun updatePickerOverlay() {
        val style = pickerStyle ?: return
        if (!hasPickedPoint) return

        style.getSourceAs<GeoJsonSource>("picker-pin")?.setGeoJson(
            Feature.fromGeometry(Point.fromLngLat(selectedLon, selectedLat))
        )

        val ring = ArrayList<Point>(49)
        val cosLat = cos(Math.toRadians(selectedLat)).coerceAtLeast(0.15)
        for (i in 0..48) {
            val angle = Math.toRadians(i * 360.0 / 48.0)
            val dLat = (radiusKm / 111.32) * cos(angle)
            val dLon = (radiusKm / (111.32 * cosLat)) * sin(angle)
            ring.add(Point.fromLngLat(selectedLon + dLon, selectedLat + dLat))
        }
        style.getSourceAs<GeoJsonSource>("picker-circle")?.setGeoJson(
            Feature.fromGeometry(Polygon.fromLngLats(listOf(ring)))
        )
    }

    private fun searchLocationInput() {
        val q = edtSearchLocation.text.toString().trim()
        if (q.isEmpty()) return
        RouteFetcher.parseCoordinatesFromText(q)?.let { pt ->
            selectedLat = pt.lat
            selectedLon = pt.lon
            selectedName = "Coordinates"
            hasPickedPoint = true
            updateSelectedLocationLabel()
            updatePickerOverlay()
            updateLocationEstimate()
            pickerMap?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(pt.lat, pt.lon), 11.0), 400)
            return
        }

        uiScope.launch {
            Toast.makeText(this@OfflineMapsActivity, "Searching $q...", Toast.LENGTH_SHORT).show()
            val found = withContext(Dispatchers.IO) { RouteFetcher.geocodePlace(q) }
            if (found != null) {
                selectedLat = found.lat
                selectedLon = found.lon
                selectedName = q
                hasPickedPoint = true
                updateSelectedLocationLabel()
                updatePickerOverlay()
                updateLocationEstimate()
                pickerMap?.animateCamera(
                    CameraUpdateFactory.newLatLngZoom(LatLng(found.lat, found.lon), 11.0),
                    450
                )
            } else {
                Toast.makeText(this@OfflineMapsActivity, "Location not found", Toast.LENGTH_SHORT).show()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun fetchCurrentGpsLocation() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(this, "Grant Location permission in Companion role first", Toast.LENGTH_SHORT).show()
            return
        }
        val cts = CancellationTokenSource()
        LocationServices.getFusedLocationProviderClient(this)
            .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.token)
            .addOnSuccessListener { loc ->
                if (loc != null) {
                    selectedLat = loc.latitude
                    selectedLon = loc.longitude
                    selectedName = "Current GPS"
                    hasPickedPoint = true
                    updateSelectedLocationLabel()
                    updatePickerOverlay()
                    updateLocationEstimate()
                    pickerMap?.animateCamera(
                        CameraUpdateFactory.newLatLngZoom(LatLng(loc.latitude, loc.longitude), 11.5),
                        450
                    )
                } else {
                    Toast.makeText(this, "GPS fix unavailable right now", Toast.LENGTH_SHORT).show()
                }
            }
    }

    private fun updateLocationEstimate() {
        val bounds = IndianStatesCatalog.boundsForRadius(selectedLat, selectedLon, radiusKm)
        val maxZoom = when {
            radiusKm <= 15.0 -> 16
            radiusKm <= 30.0 -> 15
            else -> 14
        }
        val layerMult = if (tileKind == MapStyleHelper.TileKind.BOTH) 2 else 1
        val tiles = IndianStatesCatalog.estimateTileCount(bounds, 10, maxZoom, layerMult)
        val tileMb = ((tiles * 18.0) / 1024.0).coerceAtLeast(1.0)
        val segs = IndianStatesCatalog.segmentsForBounds(
            bounds.latitudeSouth, bounds.longitudeWest, bounds.latitudeNorth, bounds.longitudeEast
        )
        val segDir = OfflineRouter.resolveSegmentsDir(this)
        val missingSegs = segs.filter { !File(segDir, it).exists() }
        val rd5Note = if (chkIncludeRouting.isChecked) {
            " + ${missingSegs.size} routing file(s) (~${missingSegs.size * 55} MB)"
        } else ""
        txtLocationEstimate.text = "Zoom 10–$maxZoom · ~$tiles tiles (~${"%.1f".format(tileMb)} MB)$rd5Note"
    }

    private fun renderStatesList(filter: String) {
        listStatesContainer.removeAllViews()
        val f = filter.trim().lowercase()
        val items = IndianStatesCatalog.allRegions.filter { f.isEmpty() || it.name.lowercase().contains(f) }
        for (region in items) {
            val row = CheckBox(this).apply {
                text = region.name
                textSize = 14f
                setTextColor(Color.parseColor("#F2F4F8"))
                setPadding(16, 20, 16, 20)
                setBackgroundResource(R.drawable.bg_box)
                isChecked = selectedStates.contains(region)
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selectedStates.add(region) else selectedStates.remove(region)
                    updateStateEstimate()
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 8 }
            listStatesContainer.addView(row, lp)
        }
    }

    private fun updateStateEstimate() {
        if (selectedStates.isEmpty()) {
            txtStateEstimate.text = "Select one or more states (caches z7–z13 map + .rd5 routing)"
            return
        }
        var tiles = 0L
        val allSegs = linkedSetOf<String>()
        for (st in selectedStates) {
            tiles += IndianStatesCatalog.estimateTileCount(st.toBounds(), 7, 13, 1)
            allSegs.addAll(IndianStatesCatalog.segmentsForBounds(st.south, st.west, st.north, st.east))
        }
        val segDir = OfflineRouter.resolveSegmentsDir(this)
        val missingSegs = allSegs.filter { !File(segDir, it).exists() }
        val tileMb = (tiles * 18.0) / 1024.0
        txtStateEstimate.text =
            "${selectedStates.size} state(s) · ~$tiles tiles (~${"%.0f".format(tileMb)} MB) + ${missingSegs.size} missing .rd5 (~${missingSegs.size * 55} MB)"
    }

    private fun startLocationDownload() {
        if (!hasPickedPoint) {
            Toast.makeText(this, "Tap the map or search a location first", Toast.LENGTH_SHORT).show()
            return
        }
        val bounds = IndianStatesCatalog.boundsForRadius(selectedLat, selectedLon, radiusKm)
        val maxZoom = when {
            radiusKm <= 15.0 -> 16.0
            radiusKm <= 30.0 -> 15.0
            else -> 14.0
        }
        val label = "$selectedName (${radiusKm.toInt()} km)"
        val styleUri = MapStyleHelper.offlineDownloadStyleUri(this, tileKind)
        val segs = if (chkIncludeRouting.isChecked) {
            IndianStatesCatalog.segmentsForBounds(
                bounds.latitudeSouth, bounds.longitudeWest, bounds.latitudeNorth, bounds.longitudeEast
            )
        } else emptyList()

        OfflineRouter.saveOfflinePlace(this, selectedName, selectedLat, selectedLon)
        enqueueDownloadJobs(
            mapJobs = listOf(MapDownloadJob(label, styleUri, bounds, 10.0, maxZoom)),
            segments = segs
        )
    }

    private fun startStatesDownload() {
        if (selectedStates.isEmpty()) {
            Toast.makeText(this, "Select at least one state", Toast.LENGTH_SHORT).show()
            return
        }
        val styleUri = MapStyleHelper.offlineDownloadStyleUri(this, MapStyleHelper.TileKind.SATELLITE)
        val mapJobs = selectedStates.map { st ->
            MapDownloadJob("${st.name} (z7–13)", styleUri, st.toBounds(), 7.0, 13.0)
        }
        val segs = linkedSetOf<String>()
        for (st in selectedStates) {
            segs.addAll(IndianStatesCatalog.segmentsForBounds(st.south, st.west, st.north, st.east))
        }
        enqueueDownloadJobs(mapJobs = mapJobs, segments = segs.toList())
    }

    private data class MapDownloadJob(
        val name: String,
        val styleUri: String,
        val bounds: LatLngBounds,
        val minZoom: Double,
        val maxZoom: Double
    )

    private fun enqueueDownloadJobs(mapJobs: List<MapDownloadJob>, segments: List<String>) {
        downloadCancelled.set(false)
        panelDownloadProgress.visibility = View.VISIBLE
        progressDownload.progress = 0
        txtDownloadStatus.text = "Preparing download..."

        uiScope.launch {
            for (job in mapJobs) {
                if (downloadCancelled.get()) break
                val ok = downloadMapRegionAwait(job)
                if (!ok && !downloadCancelled.get()) {
                    Toast.makeText(this@OfflineMapsActivity, "Tile download paused/failed: ${job.name}", Toast.LENGTH_SHORT).show()
                }
            }

            val segDir = OfflineRouter.resolveSegmentsDir(this@OfflineMapsActivity)
            for (seg in segments) {
                if (downloadCancelled.get()) break
                val target = File(segDir, seg)
                if (target.exists() && target.length() > 1024L) continue
                withContext(Dispatchers.IO) {
                    downloadSegmentFile(seg, target)
                }
            }

            panelDownloadProgress.visibility = View.GONE
            if (!downloadCancelled.get()) {
                Toast.makeText(this@OfflineMapsActivity, "Offline download complete", Toast.LENGTH_SHORT).show()
                refreshSavedList()
            } else {
                Toast.makeText(this@OfflineMapsActivity, "Download cancelled", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private suspend fun downloadMapRegionAwait(job: MapDownloadJob): Boolean =
        kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            val mgr = OfflineManager.getInstance(applicationContext)
            val def = OfflineTilePyramidRegionDefinition(
                job.styleUri,
                job.bounds,
                job.minZoom,
                job.maxZoom,
                resources.displayMetrics.density
            )
            val meta = JSONObject().apply {
                put("name", job.name)
                put("zoom", "${job.minZoom.toInt()}-${job.maxZoom.toInt()}")
            }.toString().toByteArray(Charsets.UTF_8)

            mgr.createOfflineRegion(def, meta, object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) {
                    activeOfflineRegion = offlineRegion
                    offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                        override fun onStatusChanged(status: OfflineRegionStatus) {
                            if (downloadCancelled.get()) {
                                offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                activeOfflineRegion = null
                                if (cont.isActive) cont.resumeWith(Result.success(false))
                                return
                            }
                            val req = status.requiredResourceCount.coerceAtLeast(1L)
                            val pct = ((status.completedResourceCount * 100.0) / req).toInt().coerceIn(0, 100)
                            val mb = status.completedResourceSize / (1024.0 * 1024.0)
                            progressDownload.progress = pct
                            txtDownloadStatus.text = "${job.name}: $pct% (${"%.1f".format(mb)} MB)"

                            if (status.isComplete) {
                                offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                activeOfflineRegion = null
                                if (cont.isActive) cont.resumeWith(Result.success(true))
                            }
                        }

                        override fun onError(error: OfflineRegionError) {
                            txtDownloadStatus.text = "Tile warning: ${error.message}"
                        }

                        override fun mapboxTileCountLimitExceeded(limit: Long) {
                            offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                            activeOfflineRegion = null
                            if (cont.isActive) cont.resumeWith(Result.success(false))
                        }
                    })
                    offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                }

                override fun onError(error: String) {
                    if (cont.isActive) cont.resumeWith(Result.success(false))
                }
            })
        }

    private fun downloadSegmentFile(segName: String, target: File) {
        val tmp = File(target.parentFile, "$segName.part")
        val url = URL("https://brouter.de/brouter/segments4/$segName")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", "RideLink/1.0")
        }
        try {
            if (conn.responseCode != 200) return
            val total = conn.contentLengthLong.coerceAtLeast(1L)
            var readTotal = 0L
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(16 * 1024)
                    while (!downloadCancelled.get()) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        readTotal += n
                        val pct = ((readTotal * 100L) / total).toInt().coerceIn(0, 100)
                        val mb = readTotal / (1024.0 * 1024.0)
                        runOnUiThread {
                            progressDownload.progress = pct
                            txtDownloadStatus.text = "Routing $segName: $pct% (${"%.1f".format(mb)} MB)"
                        }
                    }
                }
            }
            if (!downloadCancelled.get() && readTotal > 1024L) {
                if (target.exists()) target.delete()
                tmp.renameTo(target)
            } else {
                tmp.delete()
            }
        } catch (_: Exception) {
            tmp.delete()
        } finally {
            conn.disconnect()
        }
    }

    private fun cancelActiveDownload() {
        downloadCancelled.set(true)
        activeOfflineRegion?.setDownloadState(OfflineRegion.STATE_INACTIVE)
        panelDownloadProgress.visibility = View.GONE
    }

    private fun refreshSavedList() {
        panelSaved.removeAllViews()
        val mgr = OfflineManager.getInstance(applicationContext)
        mgr.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(offlineRegions: Array<OfflineRegion>?) {
                val regions = offlineRegions.orEmpty()
                if (regions.isEmpty()) {
                    addSavedSectionLabel("Map regions · None cached yet")
                } else {
                    addSavedSectionLabel("Map regions (${regions.size})")
                    for (reg in regions) {
                        val metaName = runCatching {
                            JSONObject(String(reg.metadata, Charsets.UTF_8)).optString("name", "Region #${reg.id}")
                        }.getOrDefault("Region #${reg.id}")
                        addSavedRow(metaName, "Cached map tiles") {
                            reg.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                                override fun onDelete() = refreshSavedList()
                                override fun onError(error: String) = Unit
                            })
                        }
                    }
                }

                val segs = OfflineRouter.listDownloadedSegments(this@OfflineMapsActivity)
                if (segs.isEmpty()) {
                    addSavedSectionLabel("Road routing (.rd5) · None downloaded")
                } else {
                    addSavedSectionLabel("Road routing (.rd5) (${segs.size})")
                    for (file in segs) {
                        val mb = "%.1f MB".format(file.length() / (1024.0 * 1024.0))
                        addSavedRow(file.name, mb) {
                            file.delete()
                            refreshSavedList()
                        }
                    }
                }
            }

            override fun onError(error: String) {
                addSavedSectionLabel("Failed listing regions: $error")
            }
        })
    }

    private fun addSavedSectionLabel(text: String) {
        val tv = TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(Color.parseColor("#8E95A5"))
            setPadding(4, 18, 4, 8)
        }
        panelSaved.addView(tv)
    }

    private fun addSavedRow(title: String, subtitle: String, onDelete: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_box)
            setPadding(24, 18, 20, 18)
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        textCol.addView(TextView(this).apply {
            text = title
            textSize = 14f
            setTextColor(Color.parseColor("#F2F4F8"))
        })
        textCol.addView(TextView(this).apply {
            text = subtitle
            textSize = 12f
            setTextColor(Color.parseColor("#8E95A5"))
        })
        row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(Button(this).apply {
            text = "Remove"
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.parseColor("#E0525E"))
            setBackgroundResource(R.drawable.bg_danger_soft)
            setOnClickListener { onDelete() }
        }, LinearLayout.LayoutParams(190, 88))

        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = 10 }
        panelSaved.addView(row, lp)
    }

    override fun onStart() {
        super.onStart()
        mapPicker.onStart()
    }

    override fun onResume() {
        super.onResume()
        mapPicker.onResume()
    }

    override fun onPause() {
        super.onPause()
        mapPicker.onPause()
    }

    override fun onStop() {
        super.onStop()
        mapPicker.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapPicker.onSaveInstanceState(outState)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        mapPicker.onLowMemory()
    }

    override fun onDestroy() {
        cancelActiveDownload()
        mapPicker.onDestroy()
        super.onDestroy()
    }
}
