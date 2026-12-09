package com.ridelink.shared

import android.bluetooth.BluetoothSocket
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID

object RideLinkConstants {
    val SPP_UUID: UUID = UUID.fromString("8a9e4c10-7b2d-4f3a-9c5e-1d2a3b4c5d6e")
    const val SERVICE_NAME = "RideLinkSPP"

    const val ACTION_ANSWER_CALL = "ANSWER_CALL"
    const val ACTION_END_CALL = "END_CALL"
    const val ACTION_TOGGLE_MUTE = "TOGGLE_MUTE"
    const val ACTION_TOGGLE_SPEAKER = "TOGGLE_SPEAKER"
    const val ACTION_ACCEPT_SWIGGY = "ACCEPT_SWIGGY"
    const val ACTION_REJECT_SWIGGY = "REJECT_SWIGGY"
    const val ACTION_SWIGGY_ADVANCE = "SWIGGY_ADVANCE"
    const val ACTION_DISMISS_SWIGGY = "DISMISS_SWIGGY"
    const val ACTION_AUTO_ANSWER_ON = "AUTO_ANSWER_ON"

    const val SWIGGY_STAGE_ACCEPT = "ACCEPT"
    const val SWIGGY_STAGE_REACHED_PICKUP = "REACHED_PICKUP"
    const val SWIGGY_STAGE_PICKED_UP = "PICKED_UP"
    const val SWIGGY_STAGE_REACHED_CUSTOMER = "REACHED_CUSTOMER"
    const val SWIGGY_STAGE_DELIVERED = "DELIVERED"
    const val ACTION_AUTO_ANSWER_OFF = "AUTO_ANSWER_OFF"
    const val ACTION_PING = "PING"
    const val ACTION_PONG = "PONG"

    const val CALL_RINGING = "RINGING"
    const val CALL_OFFHOOK = "OFFHOOK"
    const val CALL_IDLE = "IDLE"

    const val ROUTE_PHONE = "PHONE"
    const val ROUTE_SPEAKER = "SPEAKER"
    const val ROUTE_BLUETOOTH = "BLUETOOTH"
}

data class LatLon(val lat: Double, val lon: Double)

sealed class RideLinkPacket {
    data class NavUpdate(
        val active: Boolean,
        val maneuver: String,
        val distance: String,
        val street: String,
        val eta: String,
        val destLat: Double? = null,
        val destLon: Double? = null
    ) : RideLinkPacket()

    data class RoutePolyline(
        val destLabel: String,
        val points: List<LatLon>,
        val stops: List<LatLon> = emptyList()
    ) : RideLinkPacket()

    data class GpsSync(
        val lat: Double,
        val lon: Double,
        val bearing: Float = 0f,
        val speedMps: Float = 0f
    ) : RideLinkPacket()

    data class CallEvent(
        val state: String,
        val callerName: String,
        val callerNumber: String
    ) : RideLinkPacket()

    data class SwiggyOrder(
        val active: Boolean,
        val restaurant: String,
        val payout: String,
        val distance: String,
        val rawSummary: String,
        val stage: String = RideLinkConstants.SWIGGY_STAGE_ACCEPT,
        val ctaLabel: String = "ACCEPT"
    ) : RideLinkPacket()

    data class RemoteAction(
        val action: String
    ) : RideLinkPacket()

    data class AutoAnswerSync(
        val enabled: Boolean
    ) : RideLinkPacket()

    data class CallAudioState(
        val muted: Boolean,
        val speaker: Boolean,
        val route: String = RideLinkConstants.ROUTE_PHONE
    ) : RideLinkPacket()
}

object PacketCodec {
    fun encode(packet: RideLinkPacket): String {
        val obj = JSONObject()
        when (packet) {
            is RideLinkPacket.NavUpdate -> {
                obj.put("type", "nav")
                obj.put("active", packet.active)
                obj.put("maneuver", packet.maneuver)
                obj.put("distance", packet.distance)
                obj.put("street", packet.street)
                obj.put("eta", packet.eta)
                if (packet.destLat != null && packet.destLon != null) {
                    obj.put("destLat", packet.destLat)
                    obj.put("destLon", packet.destLon)
                }
            }
            is RideLinkPacket.RoutePolyline -> {
                obj.put("type", "route")
                obj.put("label", packet.destLabel)
                val arr = JSONArray()
                for (pt in packet.points) {
                    arr.put(JSONArray().put(pt.lat).put(pt.lon))
                }
                obj.put("points", arr)
                if (packet.stops.isNotEmpty()) {
                    val stopsArr = JSONArray()
                    for (st in packet.stops) {
                        stopsArr.put(JSONArray().put(st.lat).put(st.lon))
                    }
                    obj.put("stops", stopsArr)
                }
            }
            is RideLinkPacket.GpsSync -> {
                obj.put("type", "gps")
                obj.put("lat", packet.lat)
                obj.put("lon", packet.lon)
                obj.put("bearing", packet.bearing.toDouble())
                obj.put("speed", packet.speedMps.toDouble())
            }
            is RideLinkPacket.CallEvent -> {
                obj.put("type", "call")
                obj.put("state", packet.state)
                obj.put("name", packet.callerName)
                obj.put("number", packet.callerNumber)
            }
            is RideLinkPacket.SwiggyOrder -> {
                obj.put("type", "swiggy")
                obj.put("active", packet.active)
                obj.put("restaurant", packet.restaurant)
                obj.put("payout", packet.payout)
                obj.put("distance", packet.distance)
                obj.put("summary", packet.rawSummary)
                obj.put("stage", packet.stage)
                obj.put("cta", packet.ctaLabel)
            }
            is RideLinkPacket.RemoteAction -> {
                obj.put("type", "action")
                obj.put("action", packet.action)
            }
            is RideLinkPacket.AutoAnswerSync -> {
                obj.put("type", "auto_ans")
                obj.put("enabled", packet.enabled)
            }
            is RideLinkPacket.CallAudioState -> {
                obj.put("type", "call_audio")
                obj.put("muted", packet.muted)
                obj.put("speaker", packet.speaker)
                obj.put("route", packet.route)
            }
        }
        return obj.toString()
    }

    fun decode(line: String): RideLinkPacket? {
        return try {
            val obj = JSONObject(line)
            when (obj.optString("type")) {
                "nav" -> RideLinkPacket.NavUpdate(
                    active = obj.optBoolean("active", false),
                    maneuver = obj.optString("maneuver", "STRAIGHT"),
                    distance = obj.optString("distance", ""),
                    street = obj.optString("street", ""),
                    eta = obj.optString("eta", ""),
                    destLat = if (obj.has("destLat")) obj.optDouble("destLat") else null,
                    destLon = if (obj.has("destLon")) obj.optDouble("destLon") else null
                )
                "route" -> {
                    val arr = obj.optJSONArray("points") ?: JSONArray()
                    val pts = ArrayList<LatLon>(arr.length())
                    for (i in 0 until arr.length()) {
                        val pair = arr.optJSONArray(i) ?: continue
                        if (pair.length() >= 2) {
                            pts.add(LatLon(pair.optDouble(0), pair.optDouble(1)))
                        }
                    }
                    val stopsArr = obj.optJSONArray("stops") ?: JSONArray()
                    val stops = ArrayList<LatLon>(stopsArr.length())
                    for (i in 0 until stopsArr.length()) {
                        val pair = stopsArr.optJSONArray(i) ?: continue
                        if (pair.length() >= 2) {
                            stops.add(LatLon(pair.optDouble(0), pair.optDouble(1)))
                        }
                    }
                    RideLinkPacket.RoutePolyline(
                        destLabel = obj.optString("label", "Destination"),
                        points = pts,
                        stops = stops
                    )
                }
                "gps" -> RideLinkPacket.GpsSync(
                    lat = obj.optDouble("lat"),
                    lon = obj.optDouble("lon"),
                    bearing = obj.optDouble("bearing", 0.0).toFloat(),
                    speedMps = obj.optDouble("speed", 0.0).toFloat()
                )
                "call" -> RideLinkPacket.CallEvent(
                    state = obj.optString("state", RideLinkConstants.CALL_IDLE),
                    callerName = obj.optString("name", "Unknown"),
                    callerNumber = obj.optString("number", "")
                )
                "swiggy" -> RideLinkPacket.SwiggyOrder(
                    active = obj.optBoolean("active", false),
                    restaurant = obj.optString("restaurant", "New Order"),
                    payout = obj.optString("payout", ""),
                    distance = obj.optString("distance", ""),
                    rawSummary = obj.optString("summary", ""),
                    stage = obj.optString("stage", RideLinkConstants.SWIGGY_STAGE_ACCEPT),
                    ctaLabel = obj.optString("cta", "ACCEPT")
                )
                "action" -> RideLinkPacket.RemoteAction(
                    action = obj.optString("action", "")
                )
                "auto_ans" -> RideLinkPacket.AutoAnswerSync(
                    enabled = obj.optBoolean("enabled", false)
                )
                "call_audio" -> {
                    val speaker = obj.optBoolean("speaker", false)
                    val defaultRoute = if (speaker) RideLinkConstants.ROUTE_SPEAKER else RideLinkConstants.ROUTE_PHONE
                    RideLinkPacket.CallAudioState(
                        muted = obj.optBoolean("muted", false),
                        speaker = speaker,
                        route = obj.optString("route", defaultRoute)
                    )
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }
}

class BluetoothLineSession(private val socket: BluetoothSocket) {
    private val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
    private val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, Charsets.UTF_8))
    private val writeLock = Any()

    fun send(packet: RideLinkPacket) {
        val line = PacketCodec.encode(packet)
        synchronized(writeLock) {
            writer.write(line)
            writer.newLine()
            writer.flush()
        }
    }

    fun readLoop(onPacket: (RideLinkPacket) -> Unit) {
        while (socket.isConnected) {
            val line = reader.readLine() ?: break
            if (line.isBlank()) continue
            PacketCodec.decode(line)?.let(onPacket)
        }
    }

    fun closeQuietly() {
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }
}
