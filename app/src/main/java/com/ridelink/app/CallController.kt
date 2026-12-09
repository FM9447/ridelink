package com.ridelink.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.ridelink.shared.RideLinkConstants
import com.ridelink.shared.RideLinkPacket

object CallController {

    private const val TAG = "RideLinkCall"

    @Volatile
    var pendingAnswerIntent: PendingIntent? = null

    @Volatile
    var pendingEndIntent: PendingIntent? = null

    @Volatile
    var pendingMuteIntent: PendingIntent? = null

    @Volatile
    var pendingSpeakerIntent: PendingIntent? = null

    @Volatile
    var notifMutedState: Boolean? = null

    @Volatile
    var notifSpeakerState: Boolean? = null

    /** Optional Accessibility fallback registered when service is enabled. */
    @Volatile
    var accessibilityCallControl: ((control: String) -> Boolean?)? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var autoAnswerRunnable: Runnable? = null

    fun clearPendingIntents() {
        pendingAnswerIntent = null
        pendingEndIntent = null
        pendingMuteIntent = null
        pendingSpeakerIntent = null
        notifMutedState = null
        notifSpeakerState = null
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

    @Suppress("DEPRECATION")
    private fun amIsSpeaker(am: AudioManager): Boolean {
        val commSpeaker = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ||
                am.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE
        } else {
            false
        }
        return commSpeaker || am.isSpeakerphoneOn
    }

    @Suppress("DEPRECATION")
    fun detectAudioRoute(am: AudioManager): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            when (am.communicationDevice?.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_HEARING_AID -> return RideLinkConstants.ROUTE_BLUETOOTH

                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> return RideLinkConstants.ROUTE_SPEAKER

                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE -> {
                    if (am.isBluetoothScoOn) return RideLinkConstants.ROUTE_BLUETOOTH
                    if (am.isSpeakerphoneOn) return RideLinkConstants.ROUTE_SPEAKER
                    return RideLinkConstants.ROUTE_PHONE
                }
            }
        }
        if (am.isSpeakerphoneOn) return RideLinkConstants.ROUTE_SPEAKER
        if (am.isBluetoothScoOn) return RideLinkConstants.ROUTE_BLUETOOTH
        if (notifSpeakerState == true) return RideLinkConstants.ROUTE_SPEAKER
        return RideLinkConstants.ROUTE_PHONE
    }

    private var commDeviceListener: Any? = null
    private var audioStateReceiver: BroadcastReceiver? = null

    fun registerAudioMonitor(context: Context, onChanged: (RideLinkPacket.CallAudioState) -> Unit) {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && commDeviceListener == null) {
            val listener = AudioManager.OnCommunicationDeviceChangedListener {
                notifSpeakerState = null
                onChanged(currentAudioState(appCtx))
            }
            commDeviceListener = listener
            try {
                am.addOnCommunicationDeviceChangedListener(appCtx.mainExecutor, listener)
            } catch (_: Exception) {
            }
        }
        if (audioStateReceiver == null) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    when (intent?.action) {
                        AudioManager.ACTION_MICROPHONE_MUTE_CHANGED -> {
                            notifMutedState = null
                        }
                        AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED -> {
                            notifSpeakerState = null
                        }
                    }
                    onChanged(currentAudioState(appCtx))
                }
            }
            audioStateReceiver = receiver
            val filter = IntentFilter().apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    addAction(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED)
                }
                addAction(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
            }
            ContextCompat.registerReceiver(appCtx, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        }
    }

    fun unregisterAudioMonitor(context: Context) {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && am != null) {
            (commDeviceListener as? AudioManager.OnCommunicationDeviceChangedListener)?.let {
                try {
                    am.removeOnCommunicationDeviceChangedListener(it)
                } catch (_: Exception) {
                }
            }
            commDeviceListener = null
        }
        audioStateReceiver?.let {
            try {
                appCtx.unregisterReceiver(it)
            } catch (_: Exception) {
            }
            audioStateReceiver = null
        }
    }

    fun currentAudioState(context: Context): RideLinkPacket.CallAudioState {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return RideLinkPacket.CallAudioState(
                muted = notifMutedState ?: false,
                speaker = notifSpeakerState ?: false,
                route = if (notifSpeakerState == true) RideLinkConstants.ROUTE_SPEAKER else RideLinkConstants.ROUTE_PHONE
            )
        val liveRoute = detectAudioRoute(am)
        val effectiveRoute = if (liveRoute == RideLinkConstants.ROUTE_PHONE && notifSpeakerState == true) {
            RideLinkConstants.ROUTE_SPEAKER
        } else {
            liveRoute
        }
        return RideLinkPacket.CallAudioState(
            muted = notifMutedState ?: am.isMicrophoneMute,
            speaker = effectiveRoute == RideLinkConstants.ROUTE_SPEAKER,
            route = effectiveRoute
        )
    }

    fun toggleMute(context: Context): RideLinkPacket.CallAudioState {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val pi = pendingMuteIntent ?: RideLinkNotificationListener.findPendingMuteIntent()
        val prevMuted = notifMutedState ?: (am?.isMicrophoneMute == true)
        val wantMuted = !prevMuted

        if (pi != null && sendPendingIntentCompat(appCtx, pi)) {
            notifMutedState = wantMuted
            Log.d(TAG, "toggleMute via notification PendingIntent -> wantMuted=$wantMuted")
            RideLinkPrefs.log("Call Mic Mute -> $wantMuted")
            return currentAudioState(appCtx)
        }

        val a11yMuted = accessibilityCallControl?.invoke("mute")
        if (a11yMuted != null) {
            notifMutedState = a11yMuted
            Log.d(TAG, "toggleMute via Accessibility -> muted=$a11yMuted")
            RideLinkPrefs.log("Call Mic Mute -> $a11yMuted")
            return currentAudioState(appCtx)
        }

        if (am != null) {
            val prevAm = am.isMicrophoneMute
            am.isMicrophoneMute = wantMuted
            val afterAm = am.isMicrophoneMute
            Log.d(TAG, "toggleMute via AudioManager prev=$prevAm want=$wantMuted after=$afterAm")
            RideLinkPrefs.log("Call Mic Mute -> $afterAm")
        }
        return currentAudioState(appCtx)
    }

    @Suppress("DEPRECATION")
    fun toggleSpeaker(context: Context): RideLinkPacket.CallAudioState {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val pi = pendingSpeakerIntent ?: RideLinkNotificationListener.findPendingSpeakerIntent()
        val prevSpeaker = notifSpeakerState ?: (am != null && amIsSpeaker(am))
        val wantSpeaker = !prevSpeaker

        if (pi != null && sendPendingIntentCompat(appCtx, pi)) {
            notifSpeakerState = wantSpeaker
            Log.d(TAG, "toggleSpeaker via notification PendingIntent -> wantSpeaker=$wantSpeaker")
            RideLinkPrefs.log("Call Speaker -> $wantSpeaker")
            return currentAudioState(appCtx)
        }

        val a11ySpeaker = accessibilityCallControl?.invoke("speaker")
        if (a11ySpeaker != null) {
            notifSpeakerState = a11ySpeaker
            Log.d(TAG, "toggleSpeaker via Accessibility -> speaker=$a11ySpeaker")
            RideLinkPrefs.log("Call Speaker -> $a11ySpeaker")
            return currentAudioState(appCtx)
        }

        if (am != null) {
            var commSetResult: Boolean? = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (!wantSpeaker) {
                    am.clearCommunicationDevice()
                } else {
                    if (am.isBluetoothScoOn) {
                        am.isBluetoothScoOn = false
                        am.stopBluetoothSco()
                    }
                    val spk = am.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    }
                    if (spk != null) {
                        commSetResult = am.setCommunicationDevice(spk)
                    }
                }
            }
            am.isSpeakerphoneOn = wantSpeaker
            val afterComm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) am.communicationDevice?.type else -1
            Log.d(
                TAG,
                "toggleSpeaker via AudioManager want=$wantSpeaker commSetResult=$commSetResult afterCommType=$afterComm isSpkOn=${am.isSpeakerphoneOn}"
            )
            RideLinkPrefs.log("Call Speaker -> ${amIsSpeaker(am)}")
        }
        return currentAudioState(appCtx)
    }
}
