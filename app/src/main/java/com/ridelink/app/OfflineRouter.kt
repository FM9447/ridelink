package com.ridelink.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import btools.router.OsmTrack
import btools.router.RoutingContext
import btools.router.RoutingEngine
import btools.router.RoutingParamCollector
import com.ridelink.shared.LatLon
import java.io.File
import java.io.FileOutputStream
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

object OfflineRouter {

    private const val TAG = "OfflineRouter"

    private data class SavedPlace(
        val name: String,
        val norm: String,
        val lat: Double,
        val lon: Double
    )

    private var appContext: Context? = null
    private var profilesDir: File? = null
    private var segmentsDir: File? = null
    @Volatile
    private var savedPlaces: List<SavedPlace> = emptyList()
    private val routeLock = Any()

    fun init(context: Context) {
        appContext = context.applicationContext
        val profDir = File(context.filesDir, "brouter/profiles2").apply { mkdirs() }
        val segDir = resolveSegmentsDir(context)
        profilesDir = profDir
        segmentsDir = segDir

        val profileFiles = listOf("lookups.dat", "car-fast.brf", "moped.brf")
        for (name in profileFiles) {
            val target = File(profDir, name)
            if (!target.exists() || target.length() == 0L) {
                runCatching {
                    context.assets.open("brouter/profiles2/$name").use { input ->
                        FileOutputStream(target).use { output -> input.copyTo(output) }
                    }
                }.onFailure { Log.w(TAG, "Failed extracting profile $name", it) }
            }
        }
        reloadSavedPlaces(context)
    }

    fun resolveSegmentsDir(context: Context): File {
        val extRoot = context.getExternalFilesDir(null)?.apply { mkdirs() } ?: context.filesDir
        val segSub = File(extRoot, "segments4").apply { mkdirs() }
        return if (segSub.listFiles { f -> f.name.endsWith(".rd5") }?.isNotEmpty() == true) {
            segSub
        } else if (extRoot.listFiles { f -> f.name.endsWith(".rd5") }?.isNotEmpty() == true) {
            extRoot
        } else {
            segSub
        }
    }

    fun listDownloadedSegments(context: Context): List<File> {
        val segSub = File(context.getExternalFilesDir(null) ?: context.filesDir, "segments4")
        return segSub.listFiles { f -> f.isFile && f.name.endsWith(".rd5") }
            ?.sortedBy { it.name }
            ?: emptyList()
    }

    fun saveOfflinePlace(context: Context, name: String, lat: Double, lon: Double) {
        if (name.isBlank()) return
        val file = File(context.filesDir, "saved_places.tsv")
        val existing = if (file.exists()) file.readLines().toMutableList() else mutableListOf()
        val line = "${name.replace('\t', ' ')}\t$lat\t$lon"
        if (!existing.any { it.startsWith("${name.replace('\t', ' ')}\t") }) {
            existing.add(line)
            file.writeText(existing.joinToString("\n"))
        }
        reloadSavedPlaces(context)
    }

    private fun reloadSavedPlaces(context: Context) {
        val loaded = ArrayList<SavedPlace>()
        for (region in IndianStatesCatalog.allRegions) {
            val cLat = (region.south + region.north) / 2.0
            val cLon = (region.west + region.east) / 2.0
            loaded.add(SavedPlace(region.name, normalize(region.name), cLat, cLon))
        }
        val file = File(context.filesDir, "saved_places.tsv")
        if (file.exists()) {
            runCatching {
                file.readLines().forEach { line ->
                    val parts = line.split('\t')
                    if (parts.size >= 3) {
                        val name = parts[0].trim()
                        val lat = parts[1].toDoubleOrNull()
                        val lon = parts[2].toDoubleOrNull()
                        if (name.isNotEmpty() && lat != null && lon != null) {
                            loaded.add(SavedPlace(name, normalize(name), lat, lon))
                        }
                    }
                }
            }
        }
        savedPlaces = loaded
    }

    fun hasInternet(): Boolean {
        val ctx = appContext ?: return true
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (_: Exception) {
            true
        }
    }

    fun searchPlace(query: String): LatLon? {
        if (savedPlaces.isEmpty()) return null
        val q = normalize(query.substringBefore(",").trim())
        if (q.length < 2) return null

        var best: SavedPlace? = null
        var bestScore = Double.NEGATIVE_INFINITY
        for (p in savedPlaces) {
            val score = when {
                p.norm == q -> 1000.0
                p.norm.startsWith(q) -> 600.0 - (p.norm.length - q.length)
                p.norm.contains(q) -> 300.0 - (p.norm.length - q.length)
                else -> continue
            }
            if (score > bestScore) {
                bestScore = score
                best = p
            }
        }
        return best?.let { LatLon(it.lat, it.lon) }
    }

    fun routeWaypoints(
        waypoints: List<LatLon>,
        destLabel: String
    ): RouteResult? {
        if (waypoints.size < 2) return null
        val ctx = appContext
        val segDir = ctx?.let { resolveSegmentsDir(it) } ?: segmentsDir ?: return null
        val profDir = profilesDir ?: return null
        val rd5Files = segDir.listFiles { f -> f.name.endsWith(".rd5") }
        if (rd5Files == null || rd5Files.isEmpty()) {
            Log.w(TAG, "No .rd5 files found in ${segDir.absolutePath}")
            return null
        }

        val track: OsmTrack = synchronized(routeLock) {
            try {
                System.setProperty("segmentBaseDir", segDir.absolutePath)
                System.setProperty("profileBaseDir", profDir.absolutePath)
                val rc = RoutingContext().apply {
                    localFunction = "car-fast"
                }
                val col = RoutingParamCollector()
                val wpStr = waypoints.joinToString("|") { "${"%.6f".format(it.lon)},${"%.6f".format(it.lat)}" }
                val wps = col.getWayPointList(wpStr)
                val params = col.getUrlParams("profile=car-fast")
                col.setParams(rc, wps, params)

                val engine = RoutingEngine(null, null, segDir, wps, rc, 0).apply {
                    quite = true
                }
                engine.doRun(15_000L)
                engine.foundTrack ?: run {
                    Log.w(TAG, "BRouter failed: ${engine.errorMessage}")
                    return null
                }
            } catch (t: Throwable) {
                Log.w(TAG, "BRouter exception", t)
                return null
            }
        }

        val nodes = track.nodes ?: return null
        if (nodes.size < 2) return null

        val allPts = ArrayList<LatLon>(nodes.size)
        for (n in nodes) {
            allPts.add(LatLon((n.iLat - 90_000_000) / 1_000_000.0, (n.iLon - 180_000_000) / 1_000_000.0))
        }
        val pts = downsampleIfHuge(allPts, 450)

        val distMeters = track.distance.toDouble().coerceAtLeast(1.0)
        val totalMin = (track.totalSeconds / 60.0).roundToInt().coerceAtLeast(1)
        val distKm = distMeters / 1000.0
        val etaStr = "$totalMin min · ${"%.1f".format(distKm)} km"

        val (maneuver, firstTurnDist) = inferFirstTurn(allPts)
        val stepDist = formatMeters(firstTurnDist)

        return RouteResult(
            points = pts,
            maneuver = maneuver,
            distanceText = stepDist,
            streetText = destLabel.removeSuffix(" (Offline)"),
            etaText = etaStr
        )
    }

    private fun downsampleIfHuge(pts: List<LatLon>, maxCount: Int): List<LatLon> {
        if (pts.size <= maxCount) return pts
        val step = (pts.size - 1).toDouble() / (maxCount - 1)
        val res = ArrayList<LatLon>(maxCount)
        for (i in 0 until maxCount - 1) {
            res.add(pts[(i * step).toInt()])
        }
        res.add(pts.last())
        return res
    }

    private fun inferFirstTurn(pts: List<LatLon>): Pair<String, Double> {
        if (pts.size < 3) return "STRAIGHT" to haversineKm(pts.first().lat, pts.first().lon, pts.last().lat, pts.last().lon) * 1000.0
        var accum = 0.0
        val b0 = bearingDeg(pts[0], pts[1])
        for (i in 1 until pts.size - 1) {
            val seg = haversineKm(pts[i - 1].lat, pts[i - 1].lon, pts[i].lat, pts[i].lon) * 1000.0
            accum += seg
            val b1 = bearingDeg(pts[i], pts[i + 1])
            val delta = normalizeAngle(b1 - b0)
            if (accum >= 25.0 && abs(delta) >= 35.0) {
                val cmd = when {
                    abs(delta) >= 145.0 -> "UTURN"
                    delta < 0 -> "LEFT"
                    else -> "RIGHT"
                }
                return cmd to accum
            }
        }
        return "STRAIGHT" to accum.coerceAtLeast(50.0)
    }

    private fun bearingDeg(a: LatLon, b: LatLon): Double {
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return Math.toDegrees(atan2(y, x))
    }

    private fun normalizeAngle(deg: Double): Double {
        var a = deg % 360.0
        if (a > 180.0) a -= 360.0
        if (a < -180.0) a += 360.0
        return a
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        return r * 2.0 * atan2(sqrt(a), sqrt(1.0 - a))
    }

    private fun formatMeters(meters: Double): String {
        return if (meters >= 1000.0) "${"%.1f".format(meters / 1000.0)} km"
        else "${meters.roundToInt()} m"
    }

    private fun normalize(raw: String): String {
        val nfd = Normalizer.normalize(raw, Normalizer.Form.NFD)
        return nfd.replace(Regex("\\p{M}+"), "")
            .lowercase()
            .replace(Regex("[^a-z0-9 ]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
