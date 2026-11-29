package com.btcquant.app

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import kotlin.concurrent.thread

/** Optional fast mode: checks the BTC price every 15 s while a persistent notification is shown. */
class AlertService : Service() {
    @Volatile
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = Engine.fastNotification(this)
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(1, n)
            }
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            thread {
                while (running) {
                    try {
                        Engine.tick(this, Engine.lastPrice())
                    } catch (e: Exception) {
                    }
                    try {
                        Thread.sleep(15_000)
                    } catch (e: InterruptedException) {
                        break
                    }
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    companion object {
        fun setEnabled(ctx: Context, on: Boolean) {
            Engine.prefs(ctx).edit().putBoolean("fast", on).apply()
            val i = Intent(ctx, AlertService::class.java)
            if (on) {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            } else {
                ctx.stopService(i)
            }
        }

        fun isEnabled(ctx: Context) = Engine.prefs(ctx).getBoolean("fast", false)
    }
}
