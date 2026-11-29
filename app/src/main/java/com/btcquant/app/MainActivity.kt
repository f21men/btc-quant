package com.btcquant.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.setBackgroundColor(0xFF06080A.toInt())
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.addJavascriptInterface(Bridge(), "Native")
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")

        Engine.ensureChannel(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        CheckWorker.schedule(this)
        if (AlertService.isEnabled(this)) {
            try { AlertService.setEnabled(this, true) } catch (e: Exception) { }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::web.isInitialized) web.evaluateJavascript("window.onAppResume&&window.onAppResume()", null)
    }

    inner class Bridge {
        private fun reply(id: String, res: String) = runOnUiThread {
            web.evaluateJavascript("window.__cb(${JSONObject.quote(id)},${JSONObject.quote(res)})", null)
        }

        private fun err(e: Exception) = JSONObject().put("error", e.message ?: e.javaClass.simpleName).toString()

        @JavascriptInterface
        fun get(url: String, id: String) {
            thread { reply(id, try { Engine.http(url) } catch (e: Exception) { err(e) }) }
        }

        @JavascriptInterface
        fun check(id: String) {
            thread { reply(id, try { Engine.evaluate(this@MainActivity, true).toString() } catch (e: Exception) { err(e) }) }
        }

        @JavascriptInterface
        fun syncPlan(id: String) {
            thread {
                val r = try {
                    JSONObject().put("msg", Engine.syncPlan(this@MainActivity, false)).toString()
                } catch (e: Exception) {
                    JSONObject().put("error", e.message ?: e.javaClass.simpleName).toString()
                }
                reply(id, r)
            }
        }

        @JavascriptInterface
        fun planInfo(): String {
            val p = Engine.prefs(this@MainActivity)
            return JSONObject()
                .put("remote", p.getString("planRemote", "") ?: "")
                .put("checked", p.getLong("planCheckedAt", 0L))
                .put("synced", p.getLong("planSyncedAt", 0L))
                .put("error", p.getString("planError", "") ?: "")
                .toString()
        }

        @JavascriptInterface
        fun alerts(): String = Engine.allAlerts(this@MainActivity).toString()

        @JavascriptInterface
        fun addAlert(json: String): String = try {
            Engine.addAlert(this@MainActivity, json); "ok"
        } catch (e: Exception) {
            e.message ?: "Alert tidak valid"
        }

        @JavascriptInterface
        fun delAlert(id: String) = Engine.delAlert(this@MainActivity, id)

        @JavascriptInterface
        fun rearm(key: String) = Engine.rearm(this@MainActivity, key)

        @JavascriptInterface
        fun tick(price: Double): String = try {
            Engine.tick(this@MainActivity, price).toString()
        } catch (e: Exception) {
            "[]"
        }

        @JavascriptInterface
        fun setFast(on: Boolean) = runOnUiThread {
            try { AlertService.setEnabled(this@MainActivity, on) } catch (e: Exception) { }
        }

        @JavascriptInterface
        fun fastOn(): Boolean = AlertService.isEnabled(this@MainActivity)

        @JavascriptInterface
        fun getConfig(): String = Engine.loadConfig(this@MainActivity)

        @JavascriptInterface
        fun saveConfig(s: String): String = try {
            Engine.saveConfig(this@MainActivity, s); "ok"
        } catch (e: Exception) {
            e.message ?: "JSON tidak valid"
        }

        @JavascriptInterface
        fun resetConfig() = Engine.resetConfig(this@MainActivity)

        @JavascriptInterface
        fun last(): String = Engine.prefs(this@MainActivity).getString("last", "{}") ?: "{}"

        @JavascriptInterface
        fun lastError(): String = Engine.prefs(this@MainActivity).getString("lastError", "") ?: ""

        @JavascriptInterface
        fun notifAllowed(): Boolean = Engine.canNotify(this@MainActivity)

        @JavascriptInterface
        fun batteryFree(): Boolean {
            val pm = getSystemService(PowerManager::class.java)
            return pm.isIgnoringBatteryOptimizations(packageName)
        }

        @JavascriptInterface
        fun askNotif() = runOnUiThread {
            if (Build.VERSION.SDK_INT >= 33) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            }
            if (!Engine.canNotify(this@MainActivity)) {
                startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                )
            }
        }

        @SuppressLint("BatteryLife")
        @JavascriptInterface
        fun askBattery() = runOnUiThread {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                )
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        @JavascriptInterface
        fun testNotif() = Engine.notify(
            this@MainActivity, 999, "Tes notifikasi TradF",
            "Notifikasi aktif. Anda dikabari saat semua kriteria setup terpenuhi."
        )

        @JavascriptInterface
        fun version(): String = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (e: Exception) {
            ""
        }
    }
}
