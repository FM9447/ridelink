package com.ridelink.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.ridelink.shared.RideLinkPacket

object CallController {

    @Volatile
    var pendingAnswerIntent: PendingIntent? = null

    @Volatile
    var pendingEndIntent: PendingIntent? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var autoAnswerRunnable: Runnable? = null

    fun clearPendingIntents() {
        pendingAnswerIntent = null
        pendingEndIntent = null
        cancelAutoAnswer()
    }

    fun cancelAutoAnswer() {
        autoAnswerRunnable?.let { mainHandler.removeCallbacks(it) }
        autoAnswerRunnable = null
    }

    fun scheduleAutoAnswer(context: Context, delayMs: Long = 1500L) {
        if (!RideLinkPrefs.isAutoAnswerEnabled(context)) return
        cancelAutoAnswer()
        val appCtx = context.applicationContext
        val task = Runnable {
            answerCall(appCtx)
        }
        autoAnswerRunnable = task
        mainHandler.postDelayed(task, delayMs)
        RideLinkPrefs.log("Auto-answering call in ${delayMs}ms")
    }

    private fun telephonyState(context: Context): Int {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED
        ) return TelephonyManager.CALL_STATE_IDLE
        @Suppress("DEPRECATION")
        return (context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager)?.callState
            ?: TelephonyManager.CALL_STATE_IDLE
    }

    private fun sendPendingIntentCompat(context: Context, pi: PendingIntent): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val opts = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                pi.send(context, 0, null, null, null, null, opts.toBundle())
            } else {
                pi.send()
            }
            true
        } catch (e: Exception) {
            RideLinkPrefs.log("Notification PendingIntent failed: ${e.message}")
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun answerCall(context: Context): Boolean {
        cancelAutoAnswer()
        val appCtx = context.applicationContext
        val pstnRinging = telephonyState(appCtx) == TelephonyManager.CALL_STATE_RINGING
        val pi = pendingAnswerIntent ?: RideLinkNotificationListener.findPendingAnswerIntent()

        // For VoIP calls (WhatsApp/Meet/etc.) or when no PSTN ringing call exists, trigger the notification answer action immediately
        if (!pstnRinging && pi != null) {
            if (sendPendingIntentCompat(appCtx, pi)) {
                pendingAnswerIntent = null
                RideLinkPrefs.log("Answered VoIP/notification call")
                return true
            }
        }

        var answered = false
        if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.ANSWER_PHONE_CALLS)
            == PackageManager.PERMISSION_GRANTED
        ) {
            val tm = appCtx.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            if (tm != null) {
                try {
                    @Suppress("DEPRECATION")
                    tm.acceptRingingCall()
                    RideLinkPrefs.log("Requested TelecomManager acceptRingingCall")
                    answered = pstnRinging
                } catch (e: Exception) {
                    RideLinkPrefs.log("Telecom answer note: ${e.message}")
                }
            }
        } else {
            RideLinkPrefs.log("Missing ANSWER_PHONE_CALLS permission")
        }

        // If Telecom was used for a PSTN call and we also have a notification intent, fallback if still ringing
        if (answered && pi != null) {
            mainHandler.postDelayed({
                if (telephonyState(appCtx) == TelephonyManager.CALL_STATE_RINGING) {
                    if (sendPendingIntentCompat(appCtx, pi)) {
                        pendingAnswerIntent = null
                        RideLinkPrefs.log("Fallback answered call via notification action")
                    }
                }
            }, 450L)
            return true
        }

        if (!answered && pi != null && sendPendingIntentCompat(appCtx, pi)) {
            pendingAnswerIntent = null
            RideLinkPrefs.log("Answered call via notification action")
            return true
        }
        return answered
    }

    @SuppressLint("MissingPermission")
    fun endCall(context: Context): Boolean {
        cancelAutoAnswer()
        val appCtx = context.applicationContext
        val pstnActive = telephonyState(appCtx) != TelephonyManager.CALL_STATE_IDLE
        val pi = pendingEndIntent ?: RideLinkNotificationListener.findPendingEndIntent()

        if (!pstnActive && pi != null) {
            if (sendPendingIntentCompat(appCtx, pi)) {
                pendingEndIntent = null
                RideLinkPrefs.log("Ended VoIP/notification call")
                return true
            }
        }

        var ended = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(appCtx, Manifest.permission.ANSWER_PHONE_CALLS)
            == PackageManager.PERMISSION_GRANTED
        ) {
            val tm = appCtx.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            if (tm != null) {
                try {
                    @Suppress("DEPRECATION")
                    ended = tm.endCall() && pstnActive
                    RideLinkPrefs.log("End call via TelecomManager -> $ended")
                } catch (e: Exception) {
                    RideLinkPrefs.log("Telecom end failed: ${e.message}")
                }
            }
        }

        if (!ended && pi != null && sendPendingIntentCompat(appCtx, pi)) {
            pendingEndIntent = null
            RideLinkPrefs.log("Ended call via notification action")
            return true
        }
        return ended
    }

    fun currentAudioState(context: Context): RideLinkPacket.CallAudioState {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return RideLinkPacket.CallAudioState(false, false)
        val speaker = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        } else {
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn
        }
        return RideLinkPacket.CallAudioState(
            muted = am.isMicrophoneMute,
            speaker = speaker
        )
    }

    fun toggleMute(context: Context): RideLinkPacket.CallAudioState {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return RideLinkPacket.CallAudioState(false, false)
        val next = !am.isMicrophoneMute
        am.isMicrophoneMute = next
        RideLinkPrefs.log("Call Mic Mute -> $next")
        return currentAudioState(context)
    }

    fun toggleSpeaker(context: Context): RideLinkPacket.CallAudioState {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return RideLinkPacket.CallAudioState(false, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val isSpeaker = am.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            if (isSpeaker) {
                am.clearCommunicationDevice()
            } else {
                val spk = am.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                }
                if (spk != null) am.setCommunicationDevice(spk)
            }
        } else {
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = !am.isSpeakerphoneOn
        }
        val state = currentAudioState(context)
        RideLinkPrefs.log("Call Speaker -> ${state.speaker}")
        return state
    }
}
