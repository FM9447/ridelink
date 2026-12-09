package com.ridelink.app

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.ridelink.shared.RideLinkConstants
import com.ridelink.shared.RideLinkPacket
import java.util.concurrent.ConcurrentHashMap

class RideLinkNotificationListener : NotificationListenerService() {

    companion object {
        private const val PKG_GOOGLE_MAPS = "com.google.android.apps.maps"
        private const val PKG_SWIGGY_PARTNER = "in.swiggy.deliveryapp"
        private const val UNACCEPTED_OFFER_TTL_MS = 45_000L

        @Volatile
        var hasActiveSwiggyOrder: Boolean = false

        @Volatile
        var instance: RideLinkNotificationListener? = null

        fun findPendingAnswerIntent(): PendingIntent? =
            findCallIntent { it.answerIntent }

        fun findPendingEndIntent(): PendingIntent? =
            findCallIntent { it.endIntent }

        fun findPendingMuteIntent(): PendingIntent? =
            findCallIntent { it.muteIntent }

        fun findPendingSpeakerIntent(): PendingIntent? =
            findCallIntent { it.speakerIntent }

        fun findActiveCallEvent(context: Context): RideLinkPacket.CallEvent? {
            val svc = instance ?: return null
            val active = try {
                svc.activeNotifications
            } catch (_: Exception) {
                null
            } ?: return null

            for (sbn in active) {
                val notif = sbn.notification ?: continue
                if (notif.category != Notification.CATEGORY_CALL) continue
                val ex = notif.extras ?: continue
                val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
                if (title.isBlank()) continue
                val actions = extractCallActions(notif)
                val isGroupSummary = (notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0
                if (isGroupSummary && actions.answerIntent == null && actions.endIntent == null) continue

                if (actions.answerIntent != null) CallController.pendingAnswerIntent = actions.answerIntent
                if (actions.endIntent != null) CallController.pendingEndIntent = actions.endIntent
                if (actions.muteIntent != null) {
                    CallController.pendingMuteIntent = actions.muteIntent
                    CallController.notifMutedState = actions.isMuted
                }
                if (actions.speakerIntent != null) {
                    CallController.pendingSpeakerIntent = actions.speakerIntent
                    CallController.notifSpeakerState = actions.isSpeaker
                }

                val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
                val tmOffhook = if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
                    == PackageManager.PERMISSION_GRANTED
                ) {
                    @Suppress("DEPRECATION")
                    (context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager)?.callState ==
                        TelephonyManager.CALL_STATE_OFFHOOK
                } else false

                val isOngoing = (notif.flags and Notification.FLAG_ONGOING_EVENT) != 0
                val isOffhook = tmOffhook || (actions.answerIntent == null && (isOngoing || actions.hasActiveAction))
                val state = if (isOffhook) RideLinkConstants.CALL_OFFHOOK else RideLinkConstants.CALL_RINGING
                return RideLinkPacket.CallEvent(
                    state = state,
                    callerName = title,
                    callerNumber = text
                )
            }
            return null
        }

        private fun findCallIntent(selector: (CallActions) -> PendingIntent?): PendingIntent? {
            val svc = instance ?: return null
            val active = try {
                svc.activeNotifications
            } catch (_: Exception) {
                null
            } ?: return null
            for (sbn in active) {
                val notif = sbn.notification ?: continue
                if (notif.category == Notification.CATEGORY_CALL) {
                    val found = selector(extractCallActions(notif))
                    if (found != null) return found
                }
            }
            return null
        }

        private data class CallActions(
            val answerIntent: PendingIntent?,
            val endIntent: PendingIntent?,
            val muteIntent: PendingIntent?,
            val speakerIntent: PendingIntent?,
            val isMuted: Boolean?,
            val isSpeaker: Boolean?,
            val hasActiveAction: Boolean
        )

        @Suppress("DEPRECATION")
        private fun getPendingIntentExtra(notif: Notification, key: String): PendingIntent? {
            val ex = notif.extras ?: return null
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ex.getParcelable(key, PendingIntent::class.java)
            } else {
                ex.getParcelable(key)
            }
        }

        private fun extractCallActions(notif: Notification): CallActions {
            var answerIntent: PendingIntent? = null
            var endIntent: PendingIntent? = null
            var muteIntent: PendingIntent? = null
            var speakerIntent: PendingIntent? = null
            var isMuted: Boolean? = null
            var isSpeaker: Boolean? = null
            var hasActiveAction = false

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getPendingIntentExtra(notif, Notification.EXTRA_ANSWER_INTENT)?.let {
                    answerIntent = it
                }
                getPendingIntentExtra(notif, Notification.EXTRA_DECLINE_INTENT)?.let {
                    endIntent = it
                }
                getPendingIntentExtra(notif, Notification.EXTRA_HANG_UP_INTENT)?.let {
                    endIntent = it
                    hasActiveAction = true
                }
            }

            notif.actions?.forEach { action ->
                val label = action.title?.toString()?.lowercase().orEmpty()
                when {
                    "answer" in label || "accept" in label || "pick" in label || "join" in label -> {
                        if (answerIntent == null) answerIntent = action.actionIntent
                    }
                    "decline" in label || "hang" in label || "end" in label || "reject" in label -> {
                        if (endIntent == null) endIntent = action.actionIntent
                        if ("hang" in label || "end" in label) {
                            hasActiveAction = true
                        }
                    }
                    "unmute" in label -> {
                        muteIntent = action.actionIntent
                        isMuted = true
                        hasActiveAction = true
                    }
                    "mute" in label -> {
                        muteIntent = action.actionIntent
                        isMuted = false
                        hasActiveAction = true
                    }
                    "speaker" in label || "earpiece" in label || "handset" in label -> {
                        speakerIntent = action.actionIntent
                        isSpeaker = "turn off" in label || "speaker off" in label ||
                            "earpiece" in label || "handset" in label
                        hasActiveAction = true
                    }
                    "hold" in label || "audio" in label -> {
                        hasActiveAction = true
                    }
                }
            }
            return CallActions(answerIntent, endIntent, muteIntent, speakerIntent, isMuted, isSpeaker, hasActiveAction)
        }
    }

    private val ringingCallPackages = ConcurrentHashMap.newKeySet<String>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val expireOfferRunnable = Runnable {
        hasActiveSwiggyOrder = false
        SwiggyActionBridge.pendingAcceptIntent = null
        SwiggyActionBridge.pendingRejectIntent = null
        if (SwiggyAccessibilityService.instance?.hasActiveScreenStage() != true) {
            sendClearSwiggy()
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        if (RideLinkPrefs.getRole(this) == RideLinkPrefs.ROLE_COMPANION) {
            findActiveCallEvent(this)?.let { ev ->
                CompanionBtService.currentCallState = ev.state
                CompanionBtService.sendPacket(this, ev)
                if (ev.state == RideLinkConstants.CALL_OFFHOOK) {
                    CompanionBtService.sendPacket(this, CallController.currentAudioState(this))
                }
            }
        }
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        mainHandler.removeCallbacks(expireOfferRunnable)
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        instance = this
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
                val stagePair = inferSwiggyStage(title, body)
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
                    SwiggyActionBridge.pendingAcceptIntent = acceptAction?.actionIntent
                    SwiggyActionBridge.pendingRejectIntent = rejectAction?.actionIntent

                    hasActiveSwiggyOrder = true
                    mainHandler.removeCallbacks(expireOfferRunnable)
                    if (stagePair.first == RideLinkConstants.SWIGGY_STAGE_ACCEPT) {
                        mainHandler.postDelayed(expireOfferRunnable, UNACCEPTED_OFFER_TTL_MS)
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
                } else {
                    reconcileSwiggyNotifications(excludeKey = null)
                }
            }

            else -> {
                if (notif.category == Notification.CATEGORY_CALL && title.isNotBlank()) {
                    val actions = extractCallActions(notif)
                    val hasAnswerAction = actions.answerIntent != null
                    if (actions.answerIntent != null) {
                        CallController.pendingAnswerIntent = actions.answerIntent
                        ringingCallPackages.add(pkg)
                    }
                    if (actions.endIntent != null) {
                        CallController.pendingEndIntent = actions.endIntent
                    }
                    if (actions.muteIntent != null) {
                        CallController.pendingMuteIntent = actions.muteIntent
                        CallController.notifMutedState = actions.isMuted
                    }
                    if (actions.speakerIntent != null) {
                        CallController.pendingSpeakerIntent = actions.speakerIntent
                        CallController.notifSpeakerState = actions.isSpeaker
                    }

                    // Ignore empty group-summary notifications when a real call notification handles actions
                    val isGroupSummary = (notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0
                    if (isGroupSummary && !hasAnswerAction && actions.endIntent == null) {
                        return
                    }

                    val tmState = if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE)
                        == PackageManager.PERMISSION_GRANTED
                    ) {
                        @Suppress("DEPRECATION")
                        (getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager)?.callState
                            ?: TelephonyManager.CALL_STATE_IDLE
                    } else TelephonyManager.CALL_STATE_IDLE

                    val tmOffhook = tmState == TelephonyManager.CALL_STATE_OFFHOOK
                    val lowerText = text.lowercase()
                    val isOngoing = (notif.flags and Notification.FLAG_ONGOING_EVENT) != 0
                    val wasRingingNowNoAnswer = !hasAnswerAction && ringingCallPackages.remove(pkg) &&
                        (isOngoing || actions.endIntent != null)
                    val notifLooksActive = !hasAnswerAction && isOngoing &&
                        (actions.hasActiveAction || "ongoing" in lowerText || "in call" in lowerText || "dialing" in lowerText)

                    val isOffhook = tmOffhook ||
                        wasRingingNowNoAnswer ||
                        notifLooksActive ||
                        (CompanionBtService.currentCallState == RideLinkConstants.CALL_OFFHOOK && !hasAnswerAction)

                    if (isOffhook) {
                        CompanionBtService.currentCallState = RideLinkConstants.CALL_OFFHOOK
                        CallController.cancelAutoAnswer()
                        CompanionBtService.sendPacket(
                            this,
                            RideLinkPacket.CallEvent(
                                state = RideLinkConstants.CALL_OFFHOOK,
                                callerName = title,
                                callerNumber = text
                            )
                        )
                        if (actions.muteIntent != null || actions.speakerIntent != null) {
                            CompanionBtService.sendPacket(this, CallController.currentAudioState(this))
                        }
                    } else {
                        CompanionBtService.currentCallState = RideLinkConstants.CALL_RINGING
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
            ringingCallPackages.remove(sbn.packageName)
            val remainingCall = try {
                activeNotifications?.firstOrNull { other ->
                    other.key != sbn.key &&
                        other.notification?.category == Notification.CATEGORY_CALL &&
                        ((other.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0 ||
                            !other.notification.actions.isNullOrEmpty())
                }
            } catch (_: Exception) {
                null
            }
            if (remainingCall == null) {
                CallController.clearPendingIntents()
                val tmIdle = if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE)
                    == PackageManager.PERMISSION_GRANTED
                ) {
                    @Suppress("DEPRECATION")
                    (getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager)?.callState ==
                        TelephonyManager.CALL_STATE_IDLE
                } else true
                if (tmIdle && CompanionBtService.currentCallState != RideLinkConstants.CALL_IDLE) {
                    CompanionBtService.currentCallState = RideLinkConstants.CALL_IDLE
                    CompanionBtService.sendPacket(
                        this,
                        RideLinkPacket.CallEvent(
                            state = RideLinkConstants.CALL_IDLE,
                            callerName = "",
                            callerNumber = ""
                        )
                    )
                }
            }
        }
        when (sbn.packageName) {
            PKG_GOOGLE_MAPS -> {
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
            PKG_SWIGGY_PARTNER -> {
                reconcileSwiggyNotifications(excludeKey = sbn.key)
            }
        }
    }

    private fun reconcileSwiggyNotifications(excludeKey: String?) {
        val stillActiveOrder = try {
            activeNotifications?.any { other ->
                other.packageName == PKG_SWIGGY_PARTNER &&
                    other.key != excludeKey &&
                    run {
                        val ex = other.notification?.extras
                        val t = ex?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
                        val b = ex?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
                            ?.ifBlank { ex.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty() }
                            .orEmpty()
                        inferSwiggyStage(t, b) != null
                    }
            } == true
        } catch (_: Exception) {
            false
        }

        if (!stillActiveOrder) {
            hasActiveSwiggyOrder = false
            mainHandler.removeCallbacks(expireOfferRunnable)
            SwiggyActionBridge.pendingAcceptIntent = null
            SwiggyActionBridge.pendingRejectIntent = null
            if (SwiggyAccessibilityService.instance?.hasActiveScreenStage() != true) {
                sendClearSwiggy()
            }
        }
    }

    private fun sendClearSwiggy() {
        CompanionBtService.sendPacket(
            this,
            RideLinkPacket.SwiggyOrder(
                active = false,
                restaurant = "",
                payout = "",
                distance = "",
                rawSummary = "",
                stage = RideLinkConstants.SWIGGY_STAGE_ACCEPT,
                ctaLabel = "ACCEPT"
            )
        )
    }

    private fun inferSwiggyStage(title: String, body: String): Pair<String, String>? {
        val combined = "$title $body".lowercase().trim()
        if (combined.isBlank()) return null

        val nonOrderTerms = listOf(
            "missed",
            "expired",
            "cancelled",
            "canceled",
            "timed out",
            "looking for order",
            "searching for order",
            "waiting for order",
            "partner online",
            "duty on",
            "shift active"
        )
        if (nonOrderTerms.any { it in combined }) return null

        return when {
            "new order" in combined || "accept order" in combined ||
                "accept pickup" in combined || "tap to accept" in combined ||
                "order request" in combined ->
                RideLinkConstants.SWIGGY_STAGE_ACCEPT to "ACCEPT"

            "reached" in combined && ("customer" in combined || "delivery location" in combined || "drop" in combined) ->
                RideLinkConstants.SWIGGY_STAGE_REACHED_CUSTOMER to "REACHED DROP"

            "reached pickup" in combined || "reached restaurant" in combined ||
                "reached store" in combined || "arrived at" in combined ->
                RideLinkConstants.SWIGGY_STAGE_REACHED_PICKUP to "REACHED PICKUP"

            "picked up" in combined || "confirm pickup" in combined || "mark picked" in combined ->
                RideLinkConstants.SWIGGY_STAGE_PICKED_UP to "PICKED UP"

            "order delivered" in combined || "mark delivered" in combined ||
                "complete delivery" in combined || "confirm delivery" in combined ||
                Regex("\\bdelivered\\b").containsMatchIn(combined) ->
                RideLinkConstants.SWIGGY_STAGE_DELIVERED to "DELIVERED"

            else -> null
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
