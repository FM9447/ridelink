package com.ridelink.app

import android.Manifest
import android.app.Notification
import android.content.Context
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.ridelink.shared.RideLinkConstants
import com.ridelink.shared.RideLinkPacket

class RideLinkNotificationListener : NotificationListenerService() {

    companion object {
        private const val PKG_GOOGLE_MAPS = "com.google.android.apps.maps"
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

            else -> {
                if (notif.category == Notification.CATEGORY_CALL && title.isNotBlank()) {
                    var hasAnswerAction = false
                    var hasActiveAction = false
                    notif.actions?.forEach { action ->
                        val label = action.title?.toString()?.lowercase().orEmpty()
                        if (label.contains("answer") || label.contains("accept")) {
                            hasAnswerAction = true
                            CallController.pendingAnswerIntent = action.actionIntent
                        } else if (label.contains("decline") || label.contains("hang") || label.contains("end") || label.contains("reject")) {
                            CallController.pendingEndIntent = action.actionIntent
                            if (label.contains("hang") || label.contains("end")) {
                                hasActiveAction = true
                            }
                        } else if (label.contains("mute") || label.contains("speaker") || label.contains("hold")) {
                            hasActiveAction = true
                        }
                    }

                    val tmOffhook = if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE)
                        == PackageManager.PERMISSION_GRANTED
                    ) {
                        @Suppress("DEPRECATION")
                        (getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager)?.callState == TelephonyManager.CALL_STATE_OFFHOOK
                    } else false

                    val lowerText = text.lowercase()
                    val notifLooksActive = !hasAnswerAction &&
                        ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) &&
                        (hasActiveAction || "ongoing" in lowerText || "in call" in lowerText || "dialing" in lowerText)

                    val isOffhook = tmOffhook ||
                        CompanionBtService.currentCallState == RideLinkConstants.CALL_OFFHOOK ||
                        notifLooksActive

                    if (isOffhook) {
                        CallController.cancelAutoAnswer()
                        CompanionBtService.sendPacket(
                            this,
                            RideLinkPacket.CallEvent(
                                state = RideLinkConstants.CALL_OFFHOOK,
                                callerName = title,
                                callerNumber = text
                            )
                        )
                    } else {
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
