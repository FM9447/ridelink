package com.ridelink.app

import android.content.Context
import android.net.Uri
import java.io.File

object MapStyleHelper {
    const val LYR_SAT = "sat-layer"
    const val LYR_STREET = "street-layer"

    enum class TileKind { SATELLITE, STREET, BOTH }

    private const val SAT_URL =
        "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}"
    private const val STREET_URL =
        "https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/{z}/{y}/{x}"

    fun mainStyleUri(context: Context): String {
        val json = """
        {
          "version": 8,
          "sources": {
            "sat-source": {
              "type": "raster",
              "tiles": ["$SAT_URL"],
              "tileSize": 256,
              "maxzoom": 17
            },
            "street-source": {
              "type": "raster",
              "tiles": ["$STREET_URL"],
              "tileSize": 256,
              "maxzoom": 17
            }
          },
          "layers": [
            {
              "id": "$LYR_SAT",
              "type": "raster",
              "source": "sat-source",
              "layout": { "visibility": "visible" }
            },
            {
              "id": "$LYR_STREET",
              "type": "raster",
              "source": "street-source",
              "layout": { "visibility": "none" }
            }
          ]
        }
        """.trimIndent()
        return writeStyleFile(context, "ridelink_style_main.json", json)
    }

    fun offlineDownloadStyleUri(context: Context, kind: TileKind): String {
        return when (kind) {
            TileKind.BOTH -> mainStyleUri(context)
            TileKind.SATELLITE -> {
                val json = """
                {
                  "version": 8,
                  "sources": {
                    "sat-source": {
                      "type": "raster",
                      "tiles": ["$SAT_URL"],
                      "tileSize": 256,
                      "maxzoom": 17
                    }
                  },
                  "layers": [
                    { "id": "$LYR_SAT", "type": "raster", "source": "sat-source" }
                  ]
                }
                """.trimIndent()
                writeStyleFile(context, "ridelink_style_sat.json", json)
            }
            TileKind.STREET -> {
                val json = """
                {
                  "version": 8,
                  "sources": {
                    "street-source": {
                      "type": "raster",
                      "tiles": ["$STREET_URL"],
                      "tileSize": 256,
                      "maxzoom": 17
                    }
                  },
                  "layers": [
                    { "id": "$LYR_STREET", "type": "raster", "source": "street-source" }
                  ]
                }
                """.trimIndent()
                writeStyleFile(context, "ridelink_style_street.json", json)
            }
        }
    }

    private fun writeStyleFile(context: Context, name: String, json: String): String {
        val file = File(context.filesDir, name)
        if (!file.exists() || file.readText() != json) {
            file.writeText(json)
        }
        return Uri.fromFile(file).toString()
    }
}
