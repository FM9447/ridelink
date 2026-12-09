package com.ridelink.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import com.ridelink.shared.RideLinkConstants
import com.ridelink.shared.RideLinkPacket

class CallStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (RideLinkPrefs.getRole(context) != RideLinkPrefs.ROLE_COMPANION) return
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val stateStr = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        @Suppress("DEPRECATION")
        val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER) ?: ""

        val mapped = when (stateStr) {
            TelephonyManager.EXTRA_STATE_RINGING -> RideLinkConstants.CALL_RINGING
            TelephonyManager.EXTRA_STATE_OFFHOOK -> RideLinkConstants.CALL_OFFHOOK
            else -> RideLinkConstants.CALL_IDLE
        }

        CompanionBtService.currentCallState = mapped

        if (mapped == RideLinkConstants.CALL_RINGING) {
            CallController.scheduleAutoAnswer(context)
        } else if (mapped == RideLinkConstants.CALL_OFFHOOK) {
            CallController.cancelAutoAnswer()
        } else {
            CallController.clearPendingIntents()
        }

        val defaultLabel = if (mapped == RideLinkConstants.CALL_OFFHOOK) "Active Call" else "Incoming Call"
        CompanionBtService.sendPacket(
            context,
            RideLinkPacket.CallEvent(
                state = mapped,
                callerName = if (number.isNotBlank()) number else defaultLabel,
                callerNumber = number
            )
        )
        if (mapped == RideLinkConstants.CALL_OFFHOOK) {
            CompanionBtService.sendPacket(context, CallController.currentAudioState(context))
        }
    }
}
