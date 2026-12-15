package com.rifevk.nie.core

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * Keeps the process just alive enough to know when the user really dismisses
 * the app (swipe from recents). Pressing Home only backgrounds the app and
 * must keep the log, so nothing is cleared there.
 */
class TaskExitService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onTaskRemoved(rootIntent: Intent?) {
        AppLog.clear()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }
}
