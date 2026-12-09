package com.ridelink.app

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.ridelink.shared.RideLinkConstants
import com.ridelink.shared.RideLinkPacket

class RideLinkNotificationListener : NotificationListenerService() {

    companion object {
        private const val PKG_GOOGLE_MAPS = "com.google.android.apps.maps"
        private const val PKG_SWIGGY_PARTNER = "in.swiggy.deliveryapp"
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (RideLinkPrefs.getRole(this) != RideLinkPrefs.ROLE_COMPANION) return
        val pkg = sbn.packageName ?: return
        val notif = sbn.notification ?: return
        val extras = notif.extras

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()

        when (pkg) {
            PKG_GOOGLE_MAPS -> {
                if (title.isEmpty() && text.isEmpty()) return
                val fullText = bigText.ifBlank { text }
                val maneuver = inferManeuver("$title $fullText")
                CompanionBtService.sendPacket(
                    this,
                    RideLinkPacket.NavUpdate(
                        active = true,
                        maneuver = maneuver,
                        distance = title.ifBlank { "--" },
                        street = fullText.ifBlank { "Follow route" },
                        eta = subText
                    )
                )
            }

            PKG_SWIGGY_PARTNER -> {
                val body = bigText.ifBlank { text }
                val combined = "$title $body".lowercase()
                val stagePair = when {
                    "accept" in combined || "new order" in combined ->
                        RideLinkConstants.SWIGGY_STAGE_ACCEPT to "ACCEPT"
                    "reached" in combined && ("customer" in combined || "delivery" in combined || "drop" in combined) ->
                        RideLinkConstants.SWIGGY_STAGE_REACHED_CUSTOMER to "REACHED DROP"
                    "reached" in combined || "arrived" in combined ->
                        RideLinkConstants.SWIGGY_STAGE_REACHED_PICKUP to "REACHED PICKUP"
                    "picked" in combined || "pickup" in combined ->
                        RideLinkConstants.SWIGGY_STAGE_PICKED_UP to "PICKED UP"
                    "deliver" in combined ->
                        RideLinkConstants.SWIGGY_STAGE_DELIVERED to "DELIVERED"
                    else -> null
                }
                if (stagePair != null) {
                    val acceptAction = notif.actions?.firstOrNull { action ->
                        val label = action.title?.toString()?.lowercase().orEmpty()
                        label.contains("accept") || label.contains("confirm") ||
                            label.contains("reached") || label.contains("picked") || label.contains("deliver")
                    }
                    val rejectAction = notif.actions?.firstOrNull { action ->
                        val label = action.title?.toString()?.lowercase().orEmpty()
                        label.contains("reject") || label.contains("decline") || label.contains("skip")
                    }
                    if (acceptAction?.actionIntent != null) {
                        SwiggyActionBridge.pendingAcceptIntent = acceptAction.actionIntent
                    }
                    if (rejectAction?.actionIntent != null) {
                        SwiggyActionBridge.pendingRejectIntent = rejectAction.actionIntent
                    }
                    CompanionBtService.sendPacket(
                        this,
                        RideLinkPacket.SwiggyOrder(
                            active = true,
                            restaurant = title.ifBlank { "Swiggy Order Alert" },
                            payout = "",
                            distance = "",
                            rawSummary = body,
                            stage = stagePair.first,
                            ctaLabel = stagePair.second
                        )
                    )
                }
            }

            else -> {
                if (notif.category == Notification.CATEGORY_CALL && title.isNotBlank()) {
                    notif.actions?.forEach { action ->
                        val label = action.title?.toString()?.lowercase().orEmpty()
                        if (label.contains("answer") || label.contains("accept")) {
                            CallController.pendingAnswerIntent = action.actionIntent
                        } else if (label.contains("decline") || label.contains("hang") || label.contains("end") || label.contains("reject")) {
                            CallController.pendingEndIntent = action.actionIntent
                        }
                    }
                    CompanionBtService.sendPacket(
                        this,
                        RideLinkPacket.CallEvent(
                            state = RideLinkConstants.CALL_RINGING,
                            callerName = title,
                            callerNumber = text
                        )
                    )
                    CallController.scheduleAutoAnswer(this)
                }
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (RideLinkPrefs.getRole(this) != RideLinkPrefs.ROLE_COMPANION) return
        if (sbn.notification?.category == Notification.CATEGORY_CALL) {
            CallController.clearPendingIntents()
        }
        if (sbn.packageName == PKG_GOOGLE_MAPS) {
            CompanionBtService.sendPacket(
                this,
                RideLinkPacket.NavUpdate(
                    active = false,
                    maneuver = "IDLE",
                    distance = "--",
                    street = "Navigation paused",
                    eta = "--"
                )
            )
        }
    }

    private fun inferManeuver(text: String): String {
        val s = text.lowercase()
        return when {
            "u-turn" in s || "uturn" in s -> "UTURN"
            "left" in s -> "LEFT"
            "right" in s -> "RIGHT"
            "roundabout" in s || "rotary" in s -> "ROUNDABOUT"
            "arrive" in s || "destination" in s -> "ARRIVE"
            else -> "STRAIGHT"
        }
    }
}
