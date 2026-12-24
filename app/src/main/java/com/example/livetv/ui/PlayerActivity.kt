package com.example.livetv.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi

/**
 * The app's front door: the home screen icon, and the only screen other apps can start. It opens [WatchActivity]
 * and deliberately passes on nothing from the request, so another app cannot choose what plays or skip the PIN.
 */
class PlayerActivity : Activity() {

    @OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Already running: closing this leaves the app exactly where it was.
        if (isTaskRoot) startActivity(Intent(this, WatchActivity::class.java))
        finish()
    }
}
