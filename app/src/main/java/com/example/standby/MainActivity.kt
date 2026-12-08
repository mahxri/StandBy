package com.example.standby

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : ComponentActivity() {
    companion object {
        @Volatile var active = false
        @Volatile var auto = false
        const val ACTION_EXIT = "com.example.standby.EXIT"
        const val EXTRA_AUTO = "auto"
    }

    private val exitReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { if (auto) finish() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        auto = intent.getBooleanExtra(EXTRA_AUTO, false)
        if (auto) setShowWhenLocked(true)   // dock mode shows over the lock screen

        // Galaxy S23+: punch-hole camera + rounded corners → draw edge to edge, pad via insets in Compose.
        window.attributes = window.attributes.also {
            it.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        ContextCompat.registerReceiver(this, exitReceiver, IntentFilter(ACTION_EXIT), ContextCompat.RECEIVER_NOT_EXPORTED)

        setContent {
            StandByApp(applyDisplay = { night ->
                window.attributes = window.attributes.also {
                    it.screenBrightness = if (night) 0.02f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    it.preferredRefreshRate = if (night) 60f else 120f   // S23+ is a 120 Hz panel
                }
            })
        }
    }

    override fun onStart() { super.onStart(); active = true }
    override fun onStop() { super.onStop(); active = false }
    override fun onDestroy() { super.onDestroy(); unregisterReceiver(exitReceiver) }
}
