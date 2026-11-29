package com.btcquant.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Runs ~40 s after every 15m candle close, plus a 15-minute safety net. */
class CheckWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    override fun doWork(): Result {
        val ctx = applicationContext
        try {
            Engine.sweepAlerts(ctx)
        } catch (e: Exception) {
        }
        try {
            Engine.evaluate(ctx, true)
        } catch (e: Exception) {
            Engine.prefs(ctx).edit()
                .putString("lastError", "${System.currentTimeMillis()}|${e.message ?: e.javaClass.simpleName}")
                .apply()
        }
        scheduleNext(ctx)
        return Result.success()
    }

    companion object {
        private val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun scheduleNext(ctx: Context) {
            val now = System.currentTimeMillis()
            val period = 900_000L
            val next = (now / period + 1) * period + 40_000L
            val req = OneTimeWorkRequest.Builder(CheckWorker::class.java)
                .setInitialDelay(next - now, TimeUnit.MILLISECONDS)
                .setConstraints(net)
                .addTag("tick")
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("tick_$next", ExistingWorkPolicy.KEEP, req)
        }

        fun schedule(ctx: Context) {
            scheduleNext(ctx)
            val per = PeriodicWorkRequest.Builder(CheckWorker::class.java, 15, TimeUnit.MINUTES)
                .setConstraints(net)
                .build()
            WorkManager.getInstance(ctx)
                .enqueueUniquePeriodicWork("safety", ExistingPeriodicWorkPolicy.KEEP, per)
        }
    }
}
