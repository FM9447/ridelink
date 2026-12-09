package com.ridelink.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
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

    @SuppressLint("MissingPermission")
    fun answerCall(context: Context): Boolean {
        cancelAutoAnswer()
        var answered = false

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS)
            == PackageManager.PERMISSION_GRANTED
        ) {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            if (tm != null) {
                try {
                    @Suppress("DEPRECATION")
                    tm.acceptRingingCall()
                    RideLinkPrefs.log("Answered call via TelecomManager")
                    answered = true
                } catch (e: Exception) {
                    RideLinkPrefs.log("Telecom answer note: ${e.message}")
                }
            }
        } else {
            RideLinkPrefs.log("Missing ANSWER_PHONE_CALLS permission")
        }

        val pi = pendingAnswerIntent
        if (!answered && pi != null) {
            try {
                pi.send()
                pendingAnswerIntent = null
                RideLinkPrefs.log("Answered call via notification action")
                answered = true
            } catch (e: Exception) {
                RideLinkPrefs.log("Notification answer failed: ${e.message}")
            }
        }
        return answered
    }

    @SuppressLint("MissingPermission")
    fun endCall(context: Context): Boolean {
        cancelAutoAnswer()
        var ended = false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS)
            == PackageManager.PERMISSION_GRANTED
        ) {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            if (tm != null) {
                try {
                    @Suppress("DEPRECATION")
                    ended = tm.endCall()
                    RideLinkPrefs.log("End call via TelecomManager -> $ended")
                } catch (e: Exception) {
                    RideLinkPrefs.log("Telecom end failed: ${e.message}")
                }
            }
        }

        val pi = pendingEndIntent
        if (!ended && pi != null) {
            try {
                pi.send()
                pendingEndIntent = null
                RideLinkPrefs.log("Ended call via notification action")
                ended = true
            } catch (e: Exception) {
                RideLinkPrefs.log("Notification end failed: ${e.message}")
            }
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
