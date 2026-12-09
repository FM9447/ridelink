package com.ridelink.app

import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan

data class RegionPreset(
    val name: String,
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double
) {
    fun toBounds(): LatLngBounds = LatLngBounds.Builder()
        .include(LatLng(south, west))
        .include(LatLng(north, east))
        .build()
}

object IndianStatesCatalog {

    val allRegions: List<RegionPreset> = listOf(
        RegionPreset("Andaman & Nicobar Islands", 6.75, 92.15, 13.70, 94.30),
        RegionPreset("Andhra Pradesh", 12.60, 76.75, 19.15, 84.80),
        RegionPreset("Arunachal Pradesh", 26.60, 91.55, 29.46, 97.42),
        RegionPreset("Assam", 24.13, 89.68, 27.98, 96.02),
        RegionPreset("Bihar", 24.28, 83.32, 27.52, 88.29),
        RegionPreset("Chandigarh", 30.67, 76.70, 30.80, 76.85),
        RegionPreset("Chhattisgarh", 17.78, 80.24, 24.11, 84.39),
        RegionPreset("Dadra & Nagar Haveli and Daman & Diu", 20.04, 70.87, 20.76, 73.22),
        RegionPreset("Delhi (NCT)", 28.40, 76.84, 28.89, 77.35),
        RegionPreset("Goa", 14.89, 73.68, 15.80, 74.34),
        RegionPreset("Gujarat", 20.11, 68.18, 24.71, 74.48),
        RegionPreset("Haryana", 27.65, 74.46, 30.92, 77.60),
        RegionPreset("Himachal Pradesh", 30.38, 75.60, 33.24, 79.04),
        RegionPreset("Jammu & Kashmir", 32.28, 73.75, 34.70, 76.85),
        RegionPreset("Jharkhand", 21.97, 83.33, 25.35, 87.95),
        RegionPreset("Karnataka", 11.59, 74.05, 18.47, 78.59),
        RegionPreset("Kerala", 8.17, 74.85, 12.80, 77.42),
        RegionPreset("Ladakh", 32.40, 75.80, 35.90, 79.95),
        RegionPreset("Lakshadweep", 8.26, 71.95, 11.75, 73.70),
        RegionPreset("Madhya Pradesh", 21.07, 74.03, 26.87, 82.81),
        RegionPreset("Maharashtra", 15.60, 72.65, 22.03, 80.90),
        RegionPreset("Manipur", 23.83, 93.03, 25.69, 94.78),
        RegionPreset("Meghalaya", 25.03, 89.82, 26.12, 92.81),
        RegionPreset("Mizoram", 21.94, 92.26, 24.52, 93.44),
        RegionPreset("Nagaland", 25.20, 93.32, 27.04, 95.24),
        RegionPreset("Odisha", 17.78, 81.38, 22.57, 87.49),
        RegionPreset("Puducherry", 10.89, 75.50, 12.02, 79.88),
        RegionPreset("Punjab", 29.55, 73.88, 32.51, 76.94),
        RegionPreset("Rajasthan", 23.06, 69.50, 30.20, 78.27),
        RegionPreset("Sikkim", 27.08, 88.01, 28.13, 88.92),
        RegionPreset("Tamil Nadu", 8.07, 76.23, 13.56, 80.35),
        RegionPreset("Telangana", 15.83, 77.24, 19.92, 81.33),
        RegionPreset("Tripura", 22.94, 91.15, 24.53, 92.34),
        RegionPreset("Uttar Pradesh", 23.87, 77.08, 30.41, 84.64),
        RegionPreset("Uttarakhand", 28.72, 77.57, 31.46, 81.03),
        RegionPreset("West Bengal", 21.52, 85.82, 27.22, 89.88)
    )

    fun boundsForRadius(lat: Double, lon: Double, radiusKm: Double): LatLngBounds {
        val dLat = radiusKm / 111.32
        val cosLat = cos(Math.toRadians(lat)).coerceAtLeast(0.15)
        val dLon = radiusKm / (111.32 * cosLat)
        return LatLngBounds.Builder()
            .include(LatLng((lat - dLat).coerceIn(-85.0, 85.0), lon - dLon))
            .include(LatLng((lat + dLat).coerceIn(-85.0, 85.0), lon + dLon))
            .build()
    }

    fun segmentsForBounds(south: Double, west: Double, north: Double, east: Double): List<String> {
        val latStart = (floor(south / 5.0) * 5).toInt()
        val latEnd = (floor(north / 5.0) * 5).toInt()
        val lonStart = (floor(west / 5.0) * 5).toInt()
        val lonEnd = (floor(east / 5.0) * 5).toInt()
        val out = ArrayList<String>()
        var la = latStart
        while (la <= latEnd) {
            var lo = lonStart
            while (lo <= lonEnd) {
                val lonTag = if (lo >= 0) "E$lo" else "W${-lo}"
                val latTag = if (la >= 0) "N$la" else "S${-la}"
                out.add("${lonTag}_${latTag}.rd5")
                lo += 5
            }
            la += 5
        }
        return out
    }

    fun estimateTileCount(bounds: LatLngBounds, minZoom: Int, maxZoom: Int, layerCount: Int): Long {
        var total = 0L
        for (z in minZoom..maxZoom) {
            val n = 2.0.pow(z)
            val xMin = floor(((bounds.longitudeWest + 180.0) / 360.0) * n).toInt().coerceIn(0, n.toInt() - 1)
            val xMax = floor(((bounds.longitudeEast + 180.0) / 360.0) * n).toInt().coerceIn(0, n.toInt() - 1)
            val yMin = latToTileY(bounds.latitudeNorth, n)
            val yMax = latToTileY(bounds.latitudeSouth, n)
            val count = ((xMax - xMin + 1).coerceAtLeast(1)).toLong() *
                ((yMax - yMin + 1).coerceAtLeast(1)).toLong()
            total += count
        }
        return total * layerCount.coerceAtLeast(1)
    }

    private fun latToTileY(latDeg: Double, n: Double): Int {
        val latRad = Math.toRadians(latDeg.coerceIn(-85.0511, 85.0511))
        val y = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / Math.PI) / 2.0 * n
        return floor(y).toInt().coerceIn(0, n.toInt() - 1)
    }
}
