package com.ridelink.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat

class RoleSelectorActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_FORCE_PICK = "extra_force_pick"

        fun openForRoleSwitch(context: Context) {
            RideLinkPrefs.setRole(context, null)
            context.stopService(Intent(context, CompanionBtService::class.java))
            context.stopService(Intent(context, DisplayBtServerService::class.java))
            val intent = Intent(context, RoleSelectorActivity::class.java).apply {
                putExtra(EXTRA_FORCE_PICK, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
            context.startActivity(intent)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val forcePick = intent.getBooleanExtra(EXTRA_FORCE_PICK, false)
        if (!forcePick) {
            when (RideLinkPrefs.getRole(this)) {
                RideLinkPrefs.ROLE_COMPANION -> {
                    startActivity(Intent(this, CompanionActivity::class.java))
                    finish()
                    return
                }
                RideLinkPrefs.ROLE_MAIN -> {
                    startActivity(Intent(this, MainDisplayActivity::class.java))
                    finish()
                    return
                }
            }
        }

        setContentView(R.layout.activity_role_selector)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        findViewById<LinearLayout>(R.id.cardRoleCompanion).setOnClickListener {
            RideLinkPrefs.setRole(this, RideLinkPrefs.ROLE_COMPANION)
            stopService(Intent(this, DisplayBtServerService::class.java))
            startActivity(Intent(this, CompanionActivity::class.java))
            finish()
        }

        findViewById<LinearLayout>(R.id.cardRoleMain).setOnClickListener {
            RideLinkPrefs.setRole(this, RideLinkPrefs.ROLE_MAIN)
            stopService(Intent(this, CompanionBtService::class.java))
            startActivity(Intent(this, MainDisplayActivity::class.java))
            finish()
        }
    }
}
