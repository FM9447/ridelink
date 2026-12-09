package com.ridelink.app

import com.ridelink.shared.LatLon
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.math.roundToInt

data class ResolvedDestination(
    val coords: LatLon,
    val label: String
)

data class ResolvedRoutePlan(
    val stops: List<ResolvedDestination>,
    val finalDest: ResolvedDestination,
    val displayLabel: String
) {
    val allTargets: List<LatLon> get() = (stops + finalDest).map { it.coords }
    val intermediateStops: List<LatLon> get() = stops.map { it.coords }
}

data class RouteResult(
    val points: List<LatLon>,
    val maneuver: String,
    val distanceText: String,
    val streetText: String,
    val etaText: String
)

object RouteFetcher {

    fun resolveRoutePlan(input: String): ResolvedRoutePlan? {
        val raw = input.trim()
        if (raw.isEmpty()) return null

        val offlineForced = raw.startsWith("offline:", ignoreCase = true)
        val trimmed = if (offlineForced) raw.substringAfter(":").trim() else raw
        if (trimmed.isEmpty()) return null

        val urlMatch = Regex("""https?://\S+""").find(trimmed)?.value
        val expanded = if (urlMatch != null && !offlineForced && OfflineRouter.hasInternet()) {
            followRedirects(urlMatch)
        } else {
            urlMatch ?: trimmed
        }

        parseGoogleDirUrl(expanded, offlineForced)?.let { return it }
        parseGoogleQueryMultiStop(expanded, offlineForced)?.let { return it }

        val dataPins = parseAllGoogleDataPins(expanded)
        if (dataPins.size >= 2) {
            val resolvedList = dataPins.mapIndexed { idx, pt ->
                val name = if (idx == dataPins.lastIndex) "Pinned Destination" else "Stop ${idx + 1}"
                ResolvedDestination(pt, name)
            }
            return buildPlan(resolvedList)
        }

        val single = resolveSingleInput(expanded, offlineForced) ?: return null
        return ResolvedRoutePlan(
            stops = emptyList(),
            finalDest = single,
            displayLabel = single.label.removeSuffix(" (Offline)")
        )
    }

    private fun buildPlan(items: List<ResolvedDestination>): ResolvedRoutePlan? {
        if (items.isEmpty()) return null
        val stops = if (items.size > 1) items.dropLast(1) else emptyList()
        val last = items.last()
        val label = if (stops.isEmpty()) {
            last.label.removeSuffix(" (Offline)")
        } else {
            "${last.label.removeSuffix(" (Offline)")} (${stops.size} stop${if (stops.size > 1) "s" else ""})"
        }
        return ResolvedRoutePlan(stops = stops, finalDest = last, displayLabel = label)
    }

    private fun parseGoogleDirUrl(url: String, offlineForced: Boolean): ResolvedRoutePlan? {
        val dirIdx = url.indexOf("/maps/dir/", ignoreCase = true)
        if (dirIdx < 0) return null
        val after = url.substring(dirIdx + "/maps/dir/".length)
        val pathPart = after
            .substringBefore("/@")
            .substringBefore("/data=")
            .substringBefore("?")
            .trimEnd('/')
        if (pathPart.isEmpty()) return null

        val rawSegs = pathPart.split("/")
        val cleanedRaw = rawSegs.map { decodeSegment(it) }
        val targetSegs = when {
            cleanedRaw.isEmpty() -> emptyList()
            cleanedRaw.first().isEmpty() || isOriginPlaceholder(cleanedRaw.first()) ->
                cleanedRaw.drop(1).filter { it.isNotBlank() }
            cleanedRaw.size >= 2 ->
                cleanedRaw.drop(1).filter { it.isNotBlank() }
            else ->
                cleanedRaw.filter { it.isNotBlank() }
        }

        val dirCoords = parseAllDirDataCoords(url)
        val dirPinCoords = parseAllGoogleDataPins(url)
        val embedded = if (dirCoords.isNotEmpty()) dirCoords else dirPinCoords

        val resolved = ArrayList<ResolvedDestination>()
        if (targetSegs.isNotEmpty()) {
            val coordOffset = (embedded.size - targetSegs.size).coerceAtLeast(0)
            targetSegs.forEachIndexed { idx, seg ->
                val directCoord = parseCoordinatesFromText(seg)
                val matchedEmbed = embedded.getOrNull(idx + coordOffset)
                val pt = directCoord ?: matchedEmbed ?: resolveTextPlace(seg, offlineForced)
                if (pt != null) {
                    val label = if (directCoord != null) {
                        if (idx == targetSegs.lastIndex) "Destination" else "Stop ${idx + 1}"
                    } else {
                        seg
                    }
                    resolved.add(ResolvedDestination(pt, label))
                }
            }
        } else if (embedded.isNotEmpty()) {
            val stopCoords = if (embedded.size >= 2) embedded.drop(1) else embedded
            stopCoords.forEachIndexed { idx, pt ->
                val label = if (idx == stopCoords.lastIndex) "Destination" else "Stop ${idx + 1}"
                resolved.add(ResolvedDestination(pt, label))
            }
        }
        return buildPlan(resolved)
    }

    private fun parseGoogleQueryMultiStop(url: String, offlineForced: Boolean): ResolvedRoutePlan? {
        val daddrMatch = Regex("""[?&]daddr=([^&\s]+)""").find(url)
        if (daddrMatch != null) {
            val decoded = decodeSegment(daddrMatch.groupValues[1])
            val parts = decoded.split(Regex("""\s+to:\s*|to:""")).map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size >= 2) {
                val resolved = parts.mapNotNull { part ->
                    resolveTextPlace(part, offlineForced)?.let { ResolvedDestination(it, part) }
                }
                if (resolved.isNotEmpty()) return buildPlan(resolved)
            }
        }

        val destMatch = Regex("""[?&]destination=([^&\s]+)""").find(url)
        val wpMatch = Regex("""[?&]waypoints=([^&\s]+)""").find(url)
        if (destMatch != null && wpMatch != null) {
            val rawWps = decodeSegment(wpMatch.groupValues[1]).split("|").map { it.trim() }.filter { it.isNotEmpty() }
            val destStr = decodeSegment(destMatch.groupValues[1]).trim()
            val allSegs = rawWps + destStr
            val resolved = allSegs.mapNotNull { seg ->
                resolveTextPlace(seg, offlineForced)?.let { ResolvedDestination(it, seg) }
            }
            if (resolved.isNotEmpty()) return buildPlan(resolved)
        }
        return null
    }

    private fun resolveSingleInput(input: String, offlineForced: Boolean): ResolvedDestination? {
        if (offlineForced) {
            parseCoordinatesFromText(input)?.let { return ResolvedDestination(it, "Pinned Destination") }
            OfflineRouter.searchPlace(input)?.let { return ResolvedDestination(it, "$input (Offline)") }
            return null
        }

        parseGoogleDataPin(input)?.let { return ResolvedDestination(it, "Pinned Destination") }
        parseCoordinatesFromText(input)?.let { return ResolvedDestination(it, "Map Destination") }
        extractPlaceQuery(input)?.let { query ->
            resolveTextPlace(query, false)?.let { return ResolvedDestination(it, query) }
        }
        if (!input.startsWith("http", ignoreCase = true)) {
            resolveTextPlace(input, false)?.let { return ResolvedDestination(it, input) }
        }
        return null
    }

    private fun resolveTextPlace(text: String, offlineForced: Boolean): LatLon? {
        parseCoordinatesFromText(text)?.let { return it }
        return if (offlineForced) OfflineRouter.searchPlace(text) else geocodePlace(text)
    }

    private fun isOriginPlaceholder(seg: String): Boolean {
        val l = seg.lowercase().trim()
        return l == "current location" || l == "your location" || l == "my location" || l == "current+location"
    }

    private fun decodeSegment(raw: String): String {
        return try {
            URLDecoder.decode(raw, "UTF-8").replace("+", " ").trim()
        } catch (_: Exception) {
            raw.replace("+", " ").trim()
        }
    }

    private fun parseAllDirDataCoords(input: String): List<LatLon> {
        val regex = Regex("""!1d(-?\d{1,3}\.\d{3,})!2d(-?\d{1,2}\.\d{3,})""")
        return regex.findAll(input).mapNotNull { m ->
            val lon = m.groupValues[1].toDoubleOrNull() ?: return@mapNotNull null
            val lat = m.groupValues[2].toDoubleOrNull() ?: return@mapNotNull null
            validateLatLon(lat, lon)
        }.toList()
    }

    private fun parseAllGoogleDataPins(input: String): List<LatLon> {
        val regex = Regex("""!3d(-?\d{1,2}\.\d{3,})!4d(-?\d{1,3}\.\d{3,})""")
        return regex.findAll(input).mapNotNull { m ->
            val lat = m.groupValues[1].toDoubleOrNull() ?: return@mapNotNull null
            val lon = m.groupValues[2].toDoubleOrNull() ?: return@mapNotNull null
            validateLatLon(lat, lon)
        }.toList()
    }

    private fun parseGoogleDataPin(input: String): LatLon? = parseAllGoogleDataPins(input).lastOrNull()

    fun parseCoordinatesFromText(input: String): LatLon? {
        val regex = Regex("""(-?\d{1,2}\.\d{3,}),\s*(-?\d{1,3}\.\d{3,})""")
        val match = regex.find(input) ?: return null
        val lat = match.groupValues[1].toDoubleOrNull() ?: return null
        val lon = match.groupValues[2].toDoubleOrNull() ?: return null
        if (lat == 0.0 && lon == 0.0) return null
        return validateLatLon(lat, lon)
    }

    private fun validateLatLon(lat: Double, lon: Double): LatLon? {
        if (lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) return null
        return LatLon(lat, lon)
    }

    private fun followRedirects(startUrl: String): String {
        var current = startUrl
        repeat(5) {
            val conn = (URL(current).openConnection() as? HttpURLConnection) ?: return current
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 RideLink/1.0")
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: return current
                    current = URL(URL(current), loc).toString()
                } else {
                    return current
                }
            } catch (_: Exception) {
                return current
            } finally {
                conn.disconnect()
            }
        }
        return current
    }

    private fun extractPlaceQuery(text: String): String? {
        val qRegex = Regex("""[?&](?:q|query|destination)=([^&\s]+)""")
        val qMatch = qRegex.find(text)
        if (qMatch != null) {
            return decodeSegment(qMatch.groupValues[1])
        }
        val placeRegex = Regex("""/maps/place/([^/@?\s]+)""")
        val pMatch = placeRegex.find(text)
        if (pMatch != null) {
            return decodeSegment(pMatch.groupValues[1])
        }
        return null
    }

    fun geocodePlace(query: String): LatLon? {
        if (OfflineRouter.hasInternet()) {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val urlStr = "https://nominatim.openstreetmap.org/search?format=json&limit=1&q=$encoded"
            val conn = (URL(urlStr).openConnection() as? HttpURLConnection)
            if (conn != null) {
                conn.connectTimeout = 3500
                conn.readTimeout = 3500
                conn.setRequestProperty("User-Agent", "RideLink/1.0")
                try {
                    if (conn.responseCode == 200) {
                        val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                        val arr = JSONArray(body)
                        if (arr.length() > 0) {
                            val obj = arr.getJSONObject(0)
                            val lat = obj.getString("lat").toDoubleOrNull()
                            val lon = obj.getString("lon").toDoubleOrNull()
                            if (lat != null && lon != null) {
                                validateLatLon(lat, lon)?.let { return it }
                            }
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    conn.disconnect()
                }
            }
        }
        return OfflineRouter.searchPlace(query)
    }

    fun fetchMultiStopRoute(
        gpsStart: LatLon,
        plan: ResolvedRoutePlan,
        forceOffline: Boolean = false
    ): RouteResult {
        val waypoints = listOf(gpsStart) + plan.allTargets
        if (forceOffline || !OfflineRouter.hasInternet()) {
            OfflineRouter.routeWaypoints(waypoints, plan.displayLabel)?.let { return it }
            return fallbackMultiRoute(waypoints, plan.displayLabel)
        }

        val coordsPath = waypoints.joinToString(";") { "${it.lon},${it.lat}" }
        val urlStr =
            "https://router.project-osrm.org/route/v1/driving/$coordsPath?overview=full&geometries=geojson&steps=true"
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 4500
            readTimeout = 4500
            requestMethod = "GET"
            setRequestProperty("User-Agent", "RideLink/1.0")
        }
        return try {
            if (conn.responseCode != 200) {
                return OfflineRouter.routeWaypoints(waypoints, plan.displayLabel)
                    ?: fallbackMultiRoute(waypoints, plan.displayLabel)
            }
            val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            val json = JSONObject(body)
            val routes = json.optJSONArray("routes")
            if (routes == null || routes.length() == 0) {
                return OfflineRouter.routeWaypoints(waypoints, plan.displayLabel)
                    ?: fallbackMultiRoute(waypoints, plan.displayLabel)
            }

            val route = routes.getJSONObject(0)
            val coords = route.getJSONObject("geometry").getJSONArray("coordinates")
            val pts = ArrayList<LatLon>(coords.length())
            for (i in 0 until coords.length()) {
                val c = coords.getJSONArray(i)
                pts.add(LatLon(c.getDouble(1), c.getDouble(0)))
            }

            val totalDurationMin = (route.optDouble("duration", 0.0) / 60.0).roundToInt().coerceAtLeast(1)
            val totalDistKm = route.optDouble("distance", 0.0) / 1000.0
            val etaStr = "${totalDurationMin} min · ${"%.1f".format(totalDistKm)} km"

            var maneuver = "STRAIGHT"
            var stepDist = formatMeters(route.optDouble("distance", 0.0))
            var street = plan.displayLabel

            val legs = route.optJSONArray("legs")
            val steps = if (legs != null && legs.length() > 0) legs.getJSONObject(0).optJSONArray("steps") else null
            if (steps != null && steps.length() > 0) {
                val step = if (steps.length() > 1) steps.getJSONObject(1) else steps.getJSONObject(0)
                val manObj = step.optJSONObject("maneuver")
                val type = manObj?.optString("type", "").orEmpty()
                val mod = manObj?.optString("modifier", "").orEmpty()
                maneuver = mapOsrmManeuver(type, mod)
                stepDist = formatMeters(step.optDouble("distance", 0.0))
                val name = step.optString("name", "").trim()
                street = if (name.isNotBlank()) {
                    "${mod.replaceFirstChar { it.uppercase() }} onto $name".trim()
                } else {
                    plan.displayLabel
                }
            }

            RouteResult(
                points = pts,
                maneuver = maneuver,
                distanceText = stepDist,
                streetText = street,
                etaText = etaStr
            )
        } catch (_: Exception) {
            OfflineRouter.routeWaypoints(waypoints, plan.displayLabel)
                ?: fallbackMultiRoute(waypoints, plan.displayLabel)
        } finally {
            conn.disconnect()
        }
    }

    private fun fallbackMultiRoute(waypoints: List<LatLon>, destLabel: String): RouteResult {
        var distMeters = 0.0
        for (i in 0 until waypoints.lastIndex) {
            distMeters += haversineMeters(
                waypoints[i].lat, waypoints[i].lon,
                waypoints[i + 1].lat, waypoints[i + 1].lon
            )
        }
        val etaMin = ((distMeters / 1000.0) / 28.0 * 60.0).roundToInt().coerceAtLeast(1)
        val distStr = formatMeters(distMeters)
        return RouteResult(
            points = waypoints,
            maneuver = "STRAIGHT",
            distanceText = distStr,
            streetText = "$destLabel (Offline direct)",
            etaText = "~$etaMin min · $distStr"
        )
    }

    private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
            kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) *
            kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
        return r * 2.0 * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1.0 - a))
    }

    private fun formatMeters(meters: Double): String {
        return if (meters >= 1000.0) {
            "${"%.1f".format(meters / 1000.0)} km"
        } else {
            "${meters.roundToInt()} m"
        }
    }

    private fun mapOsrmManeuver(type: String, modifier: String): String {
        val t = type.lowercase()
        val m = modifier.lowercase()
        return when {
            t == "arrive" -> "ARRIVE"
            t == "roundabout" || t == "rotary" -> "ROUNDABOUT"
            "uturn" in m -> "UTURN"
            "left" in m -> "LEFT"
            "right" in m -> "RIGHT"
            else -> "STRAIGHT"
        }
    }
}
