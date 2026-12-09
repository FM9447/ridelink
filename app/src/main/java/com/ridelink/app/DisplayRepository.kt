package com.ridelink.app

import com.ridelink.shared.RideLinkConstants
import com.ridelink.shared.RideLinkPacket
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class BtStatus(
    val connected: Boolean = false,
    val label: String = "WAITING BT"
)

object DisplayRepository {
    private val _btStatus = MutableStateFlow(BtStatus())
    val btStatus: StateFlow<BtStatus> = _btStatus.asStateFlow()

    private val _navUpdate = MutableStateFlow(
        RideLinkPacket.NavUpdate(
            active = false,
            maneuver = "IDLE",
            distance = "--",
            street = "Ready for route from companion",
            eta = "--"
        )
    )
    val navUpdate: StateFlow<RideLinkPacket.NavUpdate> = _navUpdate.asStateFlow()

    private val _routePolyline = MutableStateFlow<RideLinkPacket.RoutePolyline?>(null)
    val routePolyline: StateFlow<RideLinkPacket.RoutePolyline?> = _routePolyline.asStateFlow()

    private val _gpsSync = MutableStateFlow<RideLinkPacket.GpsSync?>(null)
    val gpsSync: StateFlow<RideLinkPacket.GpsSync?> = _gpsSync.asStateFlow()

    private val _callEvent = MutableStateFlow(
        RideLinkPacket.CallEvent(RideLinkConstants.CALL_IDLE, "", "")
    )
    val callEvent: StateFlow<RideLinkPacket.CallEvent> = _callEvent.asStateFlow()

    private val _autoAnswer = MutableStateFlow(false)
    val autoAnswer: StateFlow<Boolean> = _autoAnswer.asStateFlow()

    private val _callAudioState = MutableStateFlow(RideLinkPacket.CallAudioState(false, false))
    val callAudioState: StateFlow<RideLinkPacket.CallAudioState> = _callAudioState.asStateFlow()

    private val _swiggyOrder = MutableStateFlow<RideLinkPacket.SwiggyOrder?>(null)
    val swiggyOrder: StateFlow<RideLinkPacket.SwiggyOrder?> = _swiggyOrder.asStateFlow()

    @Volatile
    private var ignoredSwiggyKey: String? = null

    fun setBtStatus(connected: Boolean, label: String) {
        _btStatus.value = BtStatus(connected, label)
    }

    fun dismissSwiggyLocally() {
        _swiggyOrder.value?.let { current ->
            ignoredSwiggyKey = swiggyKey(current)
        }
        _swiggyOrder.value = null
    }

    private fun swiggyKey(order: RideLinkPacket.SwiggyOrder): String =
        "${order.stage}|${order.restaurant}|${order.payout}|${order.distance}"

    fun onPacket(packet: RideLinkPacket) {
        when (packet) {
            is RideLinkPacket.NavUpdate -> _navUpdate.value = packet
            is RideLinkPacket.RoutePolyline -> _routePolyline.value = packet
            is RideLinkPacket.GpsSync -> _gpsSync.value = packet
            is RideLinkPacket.CallEvent -> {
                val prev = _callEvent.value
                // Never let an in-call notification update downgrade an active call back to ringing
                if (prev.state == RideLinkConstants.CALL_OFFHOOK && packet.state == RideLinkConstants.CALL_RINGING) {
                    val upgradeName = (prev.callerName == "Incoming Call" || prev.callerName == "Active Call") &&
                        packet.callerName.isNotBlank() &&
                        packet.callerName != "Incoming Call"
                    if (upgradeName) {
                        _callEvent.value = prev.copy(
                            callerName = packet.callerName,
                            callerNumber = packet.callerNumber.ifBlank { prev.callerNumber }
                        )
                    }
                    return
                }
                val keepName = (packet.callerName == "Incoming Call" || packet.callerName == "Active Call") &&
                    packet.callerNumber.isBlank() &&
                    prev.state != RideLinkConstants.CALL_IDLE &&
                    prev.callerName.isNotBlank()
                _callEvent.value = if (keepName) {
                    packet.copy(callerName = prev.callerName, callerNumber = prev.callerNumber)
                } else {
                    packet
                }
                if (packet.state == RideLinkConstants.CALL_IDLE) {
                    _callAudioState.value = RideLinkPacket.CallAudioState(false, false)
                }
            }
            is RideLinkPacket.AutoAnswerSync -> _autoAnswer.value = packet.enabled
            is RideLinkPacket.CallAudioState -> _callAudioState.value = packet
            is RideLinkPacket.SwiggyOrder -> {
                if (!packet.active) {
                    ignoredSwiggyKey = null
                    _swiggyOrder.value = null
                } else {
                    val key = swiggyKey(packet)
                    if (key != ignoredSwiggyKey) {
                        ignoredSwiggyKey = null
                        _swiggyOrder.value = packet
                    }
                }
            }
            is RideLinkPacket.RemoteAction -> Unit
        }
    }
}
