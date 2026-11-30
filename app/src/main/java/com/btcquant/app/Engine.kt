package com.btcquant.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Reads public Bitget market data (no API key, no account access) and checks
 * every setup in the plan against the last closed 15m candles.
 * It never places orders.
 */
object Engine {
    private const val API = "https://api.bitget.com/api/v2/mix/market"
    const val PLAN_URL = "https://raw.githubusercontent.com/f21men/btc-quant/main/plan.json"
    const val NEWS_URL = "https://raw.githubusercontent.com/f21men/btc-quant/main/news.json"
    private const val CHANNEL = "setup_valid"
    private const val FAST_CH = "fast_mode"
    private const val PREFS = "btcq"
    private val ID = Locale("in", "ID")

    data class K(val t: Long, val o: Double, val h: Double, val l: Double, val c: Double, val v: Double)

    fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun http(url: String): String {
        require(url.startsWith("https://api.bitget.com/") || url.startsWith("https://raw.githubusercontent.com/f21men/btc-quant/")) { "URL tidak diizinkan" }
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 10_000
        c.setRequestProperty("User-Agent", "TradF/1.0")
        try {
            val code = c.responseCode
            val body = (if (code in 200..299) c.inputStream else c.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw RuntimeException("Bitget HTTP $code")
            return body
        } finally {
            c.disconnect()
        }
    }

    fun candles(gran: String, limit: Int): List<K> {
        val j = JSONObject(http("$API/candles?symbol=BTCUSDT&productType=usdt-futures&granularity=$gran&limit=$limit"))
        val a = j.getJSONArray("data")
        val out = ArrayList<K>(a.length())
        for (i in 0 until a.length()) {
            val r = a.getJSONArray(i)
            out.add(
                K(
                    r.getString(0).toLong(), r.getString(1).toDouble(), r.getString(2).toDouble(),
                    r.getString(3).toDouble(), r.getString(4).toDouble(), r.getString(5).toDouble()
                )
            )
        }
        return out.sortedBy { it.t }
    }

    fun rsi(c: List<Double>, n: Int = 14): Double {
        if (c.size <= n) return 50.0
        var g = 0.0
        var l = 0.0
        for (i in 1..n) {
            val d = c[i] - c[i - 1]
            if (d > 0) g += d else l -= d
        }
        g /= n; l /= n
        for (i in n + 1 until c.size) {
            val d = c[i] - c[i - 1]
            g = (g * (n - 1) + max(d, 0.0)) / n
            l = (l * (n - 1) + max(-d, 0.0)) / n
        }
        return if (l == 0.0) 100.0 else 100 - 100 / (1 + g / l)
    }

    private fun fmt(v: Double) = String.format(ID, "%,.0f", v)
    private fun f1(v: Double) = String.format(ID, "%.1f", v)

    fun loadConfig(ctx: Context): String =
        prefs(ctx).getString("config", null)
            ?: ctx.assets.open("setups.json").bufferedReader().use { it.readText() }

    fun saveConfig(ctx: Context, s: String) {
        val o = JSONObject(s)
        val arr = o.getJSONArray("setups")
        for (i in 0 until arr.length()) {
            val x = arr.getJSONObject(i)
            for (k in listOf("zLo", "zHi", "confirm", "entry", "sl", "tp1")) x.getDouble(k)
        }
        val p = prefs(ctx)
        val ed = p.edit().putString("config", o.toString())
        p.all.keys.filter { it.startsWith("cancelled_") }.forEach { ed.remove(it) }
        ed.apply()
    }

    /**
     * Pulls plan.json from the GitHub repo. A plan is applied when its "updated" value
     * differs from the last plan pulled, so a manual edit stays until the next new plan.
     * Returns a status line for the UI.
     */
    fun syncPlan(ctx: Context, doNotify: Boolean): String {
        val p = prefs(ctx)
        val body = http(PLAN_URL + "?t=" + System.currentTimeMillis() / 60_000)
        val o = JSONObject(body)
        o.getJSONArray("setups")
        val upd = o.optString("updated", "")
        val now = System.currentTimeMillis()
        p.edit().putLong("planCheckedAt", now).apply()
        if (upd.isEmpty() || upd == p.getString("planRemote", null)) return "Plan sudah terbaru ($upd)"
        saveConfig(ctx, o.toString())
        p.edit().putString("planRemote", upd).putLong("planSyncedAt", now).apply()
        if (doNotify) notify(ctx, 300, "Plan baru TradF 📋", "Plan $upd sudah aktif. " + o.optString("note", ""))
        return "Plan baru dimuat ($upd)"
    }

    /* ---------------- macro agenda ---------------- */

    fun syncNews(ctx: Context) {
        val body = http(NEWS_URL + "?t=" + System.currentTimeMillis() / 60_000)
        JSONObject(body).getJSONArray("events")
        prefs(ctx).edit().putString("news", body).apply()
    }

    private fun events(ctx: Context): JSONArray =
        try { JSONObject(prefs(ctx).getString("news", "{}") ?: "{}").optJSONArray("events") ?: JSONArray() } catch (e: Exception) { JSONArray() }

    /** High-impact release within ±15 minutes of now, or null. */
    fun eventNear(ctx: Context, now: Long): JSONObject? {
        val ev = events(ctx)
        for (i in 0 until ev.length()) {
            val e = ev.getJSONObject(i)
            if (e.optString("impact") == "high" && abs(e.optLong("ts") - now) <= 15 * 60_000L) return e
        }
        return null
    }

    /** Warns once, about 30 minutes before each high-impact release. */
    fun eventWarnings(ctx: Context, now: Long) {
        val p = prefs(ctx)
        val ev = events(ctx)
        val ed = p.edit()
        for (i in 0 until ev.length()) {
            val e = ev.getJSONObject(i)
            val ts = e.optLong("ts")
            if (e.optString("impact") != "high" || ts - now <= 0 || ts - now > 40 * 60_000L) continue
            val key = "ev_" + ts + "_" + e.optString("name").hashCode()
            if (p.getBoolean(key, false)) continue
            ed.putBoolean(key, true)
            val hm = java.text.SimpleDateFormat("HH:mm", ID).apply { timeZone = java.util.TimeZone.getTimeZone("Asia/Makassar") }.format(java.util.Date(ts))
            notify(ctx, 500 + (key.hashCode() and 0xffff), "⚠️ ${e.optString("name")} · $hm WITA",
                "Rilis data besar ±${(ts - now) / 60_000} menit lagi. Hindari entry 15 menit sebelum dan sesudahnya. " + e.optString("info"))
        }
        ed.apply()
    }

    /* ---------------- price alerts ---------------- */

    private fun alertKey(src: String, a: JSONObject) =
        "${src}_${a.optString("id")}_${a.getDouble("p").toLong()}_${a.optString("dir", "cross")}"

    fun userAlerts(ctx: Context): JSONArray =
        try { JSONArray(prefs(ctx).getString("userAlerts", "[]")) } catch (e: Exception) { JSONArray() }

    fun allAlerts(ctx: Context): JSONArray {
        val p = prefs(ctx)
        val out = JSONArray()
        val cfg = try { JSONObject(loadConfig(ctx)) } catch (e: Exception) { JSONObject() }
        fun add(src: String, a: JSONObject, i: Int) {
            if (!a.has("p")) return
            val key = alertKey(src, a)
            out.put(
                JSONObject().put("id", a.optString("id", "P${i + 1}")).put("p", a.getDouble("p"))
                    .put("dir", a.optString("dir", "cross")).put("t", a.optString("t", ""))
                    .put("src", src).put("key", key).put("fired", p.getLong("fired_$key", 0L))
            )
        }
        val pa = cfg.optJSONArray("alerts") ?: JSONArray()
        for (i in 0 until pa.length()) add("plan", pa.getJSONObject(i), i)
        val ua = userAlerts(ctx)
        for (i in 0 until ua.length()) add("user", ua.getJSONObject(i), i)
        return out
    }

    fun addAlert(ctx: Context, json: String) {
        val a = JSONObject(json)
        val px = a.getDouble("p")
        require(px > 0) { "Harga tidak valid" }
        a.put("id", "U" + System.currentTimeMillis())
        if (a.optString("dir").isEmpty()) a.put("dir", "cross")
        val ua = userAlerts(ctx)
        ua.put(a)
        prefs(ctx).edit().putString("userAlerts", ua.toString()).apply()
    }

    fun delAlert(ctx: Context, id: String) {
        val ua = userAlerts(ctx)
        val out = JSONArray()
        for (i in 0 until ua.length()) if (ua.getJSONObject(i).optString("id") != id) out.put(ua.getJSONObject(i))
        prefs(ctx).edit().putString("userAlerts", out.toString()).apply()
    }

    fun rearm(ctx: Context, key: String) {
        prefs(ctx).edit().remove("fired_$key").apply()
    }

    /** Fires every armed alert whose price lies between the previous price and the range [lo, hi]. */
    @Synchronized
    fun checkRange(ctx: Context, lo0: Double, hi0: Double, last: Double): JSONArray {
        val p = prefs(ctx)
        val prev = p.getString("lastPx", null)?.toDoubleOrNull()
        val fired = JSONArray()
        val ed = p.edit().putString("lastPx", last.toString()).putLong("lastPxAt", System.currentTimeMillis())
        if (prev == null) { ed.apply(); return fired }
        val lo = min(lo0, prev)
        val hi = max(hi0, prev)
        val all = allAlerts(ctx)
        for (i in 0 until all.length()) {
            val a = all.getJSONObject(i)
            if (a.getLong("fired") > 0) continue
            val lv = a.getDouble("p")
            if (lv < lo || lv > hi) continue
            val up = prev < lv
            val dir = a.getString("dir")
            if (dir == "above" && !up) continue
            if (dir == "below" && up) continue
            ed.putLong("fired_${a.getString("key")}", System.currentTimeMillis())
            val arrow = if (up) "naik ▲" else "turun ▼"
            val label = a.optString("t").ifEmpty { "Alert harga" }
            notify(ctx, 400 + (a.getString("key").hashCode() and 0xffff), "🔔 BTC ${fmt(lv)} tersentuh ($arrow)", "$label · harga ${fmt(last)}")
            fired.put(a)
        }
        ed.apply()
        return fired
    }

    fun tick(ctx: Context, price: Double): JSONArray = checkRange(ctx, price, price, price)

    /** Background sweep: uses 1m candles since the last known price so touches between checks are caught. */
    fun sweepAlerts(ctx: Context) {
        val since = prefs(ctx).getLong("lastPxAt", 0L)
        val k = candles("1m", 100).filter { it.t + 60_000L > since }
        if (k.isEmpty()) return
        checkRange(ctx, k.minOf { it.l }, k.maxOf { it.h }, k.last().c)
    }

    fun lastPrice(): Double = candles("1m", 3).last().c

    fun fastNotification(ctx: Context): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(FAST_CH) == null) {
                nm.createNotificationChannel(NotificationChannel(FAST_CH, "Mode alert cepat", NotificationManager.IMPORTANCE_LOW))
            }
        }
        val pi = PendingIntent.getActivity(
            ctx, 1, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE
        )
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, FAST_CH) else Notification.Builder(ctx)
        return b.setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("TradF · alert cepat aktif")
            .setContentText("Harga BTC dicek tiap 15 detik")
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }

    fun resetConfig(ctx: Context) {
        val p = prefs(ctx)
        val ed = p.edit().remove("config")
        p.all.keys.filter { it.startsWith("cancelled_") }.forEach { ed.remove(it) }
        ed.apply()
    }

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                val ch = NotificationChannel(CHANNEL, "Setup valid", NotificationManager.IMPORTANCE_HIGH)
                ch.description = "Semua kriteria setup terpenuhi atau setup batal"
                ch.enableVibration(true)
                nm.createNotificationChannel(ch)
            }
        }
    }

    fun canNotify(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    fun notify(ctx: Context, id: Int, title: String, text: String) {
        if (!canNotify(ctx)) return
        ensureChannel(ctx)
        val intent = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(ctx, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        val b: Notification.Builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(ctx, CHANNEL)
        } else {
            Notification.Builder(ctx).setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL)
        }
        val n = b.setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(id, n)
    }

    /** Checks every enabled setup; sends a notification once per candle when all criteria pass. */
    fun evaluate(ctx: Context, doNotify: Boolean): JSONObject {
        try { syncPlan(ctx, doNotify) } catch (e: Exception) { prefs(ctx).edit().putString("planError", e.message ?: "gagal").apply() }
        try { syncNews(ctx) } catch (e: Exception) { }
        if (doNotify) try { eventWarnings(ctx, System.currentTimeMillis()) } catch (e: Exception) { }
        val cfg = JSONObject(loadConfig(ctx))
        val setups = cfg.getJSONArray("setups")
        val risk = cfg.optDouble("risk", 2.5)
        val now = System.currentTimeMillis()
        val k15 = candles("15m", 100)
        val k1h = candles("1H", 100)
        val closed = k15.filter { it.t + 900_000L <= now }
        val h1c = k1h.filter { it.t + 3_600_000L <= now }
        val price = k15.last().c
        val rsi1h = rsi(k1h.map { it.c })
        val p = prefs(ctx)
        val ed = p.edit()
        val out = JSONArray()
        val cands = closed.takeLast(2)
        val lastH = h1c.lastOrNull()
        val evNear = eventNear(ctx, now)

        for (i in 0 until setups.length()) {
            val s = setups.getJSONObject(i)
            val id = s.optString("id", "S${i + 1}")
            if (!s.optBoolean("enabled", true)) {
                out.put(JSONObject().put("id", id).put("status", "OFF"))
                continue
            }
            val short = s.optString("side", "SHORT").uppercase() == "SHORT"
            val zLo = s.getDouble("zLo")
            val zHi = s.getDouble("zHi")
            val sl = s.getDouble("sl")
            val entry = s.getDouble("entry")
            val tp1 = s.getDouble("tp1")
            val tp2 = s.optDouble("tp2", tp1)
            val confirm = s.getDouble("confirm")
            val maxRun = s.optDouble("maxRun", 300.0)
            val volMult = s.optDouble("volMult", 1.5)
            val needVol = s.optBoolean("needVol", false)
            val rsiMin = s.optDouble("rsiMin", 30.0)
            val rsiMax = s.optDouble("rsiMax", 70.0)

            val cancelled = lastH != null && (
                (s.has("cancel1hCloseAbove") && lastH.c > s.getDouble("cancel1hCloseAbove")) ||
                    (s.has("cancel1hCloseBelow") && lastH.c < s.getDouble("cancel1hCloseBelow"))
                )

            var best: JSONObject? = null
            for (k in cands) {
                val idx = closed.indexOf(k)
                val prev = closed.subList(max(0, idx - 20), idx)
                val avg = if (prev.isEmpty()) k.v else prev.map { it.v }.average()
                val volX = if (avg > 0) k.v / avg else 0.0
                val rng = max(k.h - k.l, 1e-9)
                val checks = JSONArray()
                fun add(name: String, ok: Boolean, info: String) {
                    checks.put(JSONObject().put("n", name).put("ok", ok).put("i", info))
                }
                if (short) {
                    add("Harga di zona", k.h >= zLo && k.h < sl, "high ${fmt(k.h)} · zona ${fmt(zLo)}–${fmt(zHi)}")
                    add(
                        "Candle 15m reject close",
                        k.c < k.o && k.c < confirm && (k.h - max(k.o, k.c)) >= 0.3 * rng,
                        "close ${fmt(k.c)} harus < ${fmt(confirm)}, merah, ekor atas"
                    )
                    add("RSI 1H > ${rsiMin.toInt()}", rsi1h > rsiMin, "RSI 1H ${f1(rsi1h)}")
                } else {
                    add("Harga di zona", k.l <= zHi && k.l > sl, "low ${fmt(k.l)} · zona ${fmt(zLo)}–${fmt(zHi)}")
                    add(
                        "Candle 15m reject close",
                        k.c > k.o && k.c > confirm && (min(k.o, k.c) - k.l) >= 0.3 * rng,
                        "close ${fmt(k.c)} harus > ${fmt(confirm)}, hijau, ekor bawah"
                    )
                    add("RSI 1H < ${rsiMax.toInt()}", rsi1h < rsiMax, "RSI 1H ${f1(rsi1h)}")
                }
                add(
                    "Volume ≥ ${f1(volMult)}×",
                    if (needVol) volX >= volMult else true,
                    "${f1(volX)}× rata-rata 20" + if (needVol) "" else " (bonus)"
                )
                add("Belum lari > ${maxRun.toInt()}", abs(price - entry) <= maxRun, "harga ${fmt(price)} · entry ${fmt(entry)}")
                if (s.has("sweep")) {
                    val sw = s.getDouble("sweep")
                    val swept = if (short) closed.takeLast(6).any { it.h >= sw } else closed.takeLast(6).any { it.l <= sw }
                    add("Klaster likuidasi tersapu", swept, "klaster ${fmt(sw)}")
                }
                add(
                    "Tidak ada rilis data besar ±15 menit",
                    evNear == null,
                    if (evNear == null) "aman" else evNear.optString("name") + " (jeda dulu)"
                )
                if (s.has("pre1hCloseBelow")) {
                    val lv = s.getDouble("pre1hCloseBelow")
                    add("Close 1H < ${fmt(lv)}", h1c.takeLast(8).any { it.c < lv }, "konfirmasi breakdown")
                }
                if (s.has("pre1hCloseAbove")) {
                    val lv = s.getDouble("pre1hCloseAbove")
                    add("Close 1H > ${fmt(lv)}", h1c.takeLast(8).any { it.c > lv }, "konfirmasi breakout")
                }
                var okN = 0
                for (j in 0 until checks.length()) if (checks.getJSONObject(j).getBoolean("ok")) okN++
                val all = okN == checks.length()
                val o = JSONObject()
                    .put("id", id).put("side", if (short) "SHORT" else "LONG")
                    .put("candle", k.t).put("ok", okN).put("total", checks.length())
                    .put("checks", checks)
                    .put("status", if (cancelled) "BATAL" else if (all) "VALID" else "MENUNGGU")
                if (best == null || okN >= best.getInt("ok")) best = o

                if (all && !cancelled && doNotify) {
                    val key = "n_${id}_${k.t}"
                    if (!p.getBoolean(key, false)) {
                        ed.putBoolean(key, true)
                        val size = risk / (abs(entry - sl) / entry)
                        notify(
                            ctx, 100 + i,
                            "$id ${if (short) "SHORT" else "LONG"} VALID ✅ · BTC ${fmt(price)}",
                            "Entry ${fmt(entry)} · SL ${fmt(sl)} · TP ${fmt(tp1)} / ${fmt(tp2)}\n" +
                                "Posisi ±\$${String.format(ID, "%.0f", size)} (risk \$${f1(risk)}). " +
                                "SL wajib, cek max open. Bukan saran keuangan."
                        )
                    }
                }
            }
            if (cancelled && doNotify && lastH != null && !p.getBoolean("cancelled_$id", false)) {
                ed.putBoolean("cancelled_$id", true)
                notify(ctx, 200 + i, "$id BATAL ❌", "Close 1H ${fmt(lastH.c)} melewati batas batal. Jangan entry setup ini.")
            }
            out.put(best ?: JSONObject().put("id", id).put("status", "NO DATA"))
        }
        val rep = JSONObject().put("time", now).put("price", price).put("rsi1h", rsi1h).put("setups", out)
        ed.putString("last", rep.toString()).remove("lastError")
        ed.apply()
        return rep
    }
}
