package com.spenyo.app

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

class MainActivity : ComponentActivity() {
    private val model: AppModel by viewModels()

    /** Pages, status bar and pop-ups all follow the look chosen in Settings. */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        Look.of(base).night?.let { night -> applyOverrideConfiguration(Configuration().apply { fontScale = 0f; uiMode = night }) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keeps balances out of screenshots and the recent-apps preview.
        if (!BuildConfig.DEBUG) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        lifecycle.addObserver(LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> ReviewAlert.appOpen = true
                // Also on coming back from the phone's settings, where a permission can change.
                Lifecycle.Event.ON_RESUME -> model.resumed()
                Lifecycle.Event.ON_STOP -> ReviewAlert.appOpen = false
                else -> {}
            }
        })
        // Opening the app from the list of recent apps repeats the old intent.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) opened(intent)
        setContent { SpenyoTheme { Spenyo(model) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        opened(intent)
    }

    private fun opened(intent: Intent) { if (intent.action == ReviewAlert.REVIEW) model.reviewWanted = true }
}
