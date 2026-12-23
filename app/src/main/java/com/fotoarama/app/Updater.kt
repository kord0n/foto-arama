package com.fotoarama.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Yeni sürümü GitHub'dan alıp kurar. Android yalnızca aynı anahtarla imzalanmış APK'yı kabul eder.
 * "Bilinmeyen uygulama yükleme" izni bir kez verilince sonraki kurulumlar sessiz yapılır.
 */
object Updater {
    private val INFO = if (BuildConfig.DEBUG) "http://10.0.2.2:8787/surum.json" else "https://api.github.com/repos/kord0n/foto-arama/releases/latest"
    private const val APK = "fotografli-arama.apk"
    var tick by mutableIntStateOf(0); private set

    private fun prefs(c: Context) = c.getSharedPreferences("update", Context.MODE_PRIVATE)
    fun auto(c: Context) = prefs(c).getBoolean("auto", true)
    fun setAuto(c: Context, on: Boolean) { prefs(c).edit().putBoolean("auto", on).commit(); tick++ }
    fun allowed(c: Context) = c.packageManager.canRequestPackageInstalls()
    fun message(c: Context) = prefs(c).getString("msg", null)
    fun note(c: Context, s: String?) { prefs(c).edit().putString("msg", s).commit(); tick++ }

    /** Kurulu olandan yeni sürümün adı ya da null. */
    fun available(c: Context) = prefs(c).getString("latest", null)?.takeIf { newer(it, BuildConfig.VERSION_NAME) }

    private fun newer(a: String, b: String): Boolean {
        val (x, y) = listOf(a, b).map { v -> v.split('.').map { it.toIntOrNull() ?: 0 } }
        for (i in 0 until maxOf(x.size, y.size)) (x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }).let { if (it != 0) return it > 0 }
        return false
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000; readTimeout = 60_000
        if (responseCode != 200) { disconnect(); throw IOException("HTTP") }
    }

    /** Uygulama her açıldığında çağrılabilir; zorlanmadıkça altı saatte bir bakar. */
    @Synchronized fun check(c: Context, force: Boolean) {
        if (!force && System.currentTimeMillis() - prefs(c).getLong("checked", 0) in 0..21_600_000) return
        try {
            val o = JSONObject(open(INFO).run { try { inputStream.use { it.readBytes().decodeToString() } } finally { disconnect() } })
            val assets = o.getJSONArray("assets")
            val url = (0 until assets.length()).map { assets.getJSONObject(it) }.first { it.getString("name") == APK }.getString("browser_download_url")
            prefs(c).edit().putString("latest", o.getString("tag_name").removePrefix("v")).putString("url", url)
                .putLong("checked", System.currentTimeMillis()).remove("msg").commit()
        } catch (e: Exception) { if (force) prefs(c).edit().putString("msg", "Denetlenemedi, interneti kontrol edin").commit() }
        tick++
    }

    @Synchronized fun install(c: Context) {
        val url = prefs(c).getString("url", null) ?: return
        if (available(c) == null || !allowed(c)) return
        note(c, "İndiriliyor")
        val pi = c.packageManager.packageInstaller
        pi.mySessions.forEach { runCatching { pi.abandonSession(it.sessionId) } }
        var id = -1
        try {
            id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(c.packageName)
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            })
            pi.openSession(id).use { s ->
                val h = open(url)
                try {
                    val size = h.contentLengthLong
                    s.openWrite(APK, 0, size).use { out ->
                        val n = h.inputStream.use { it.copyTo(out) }
                        if (size >= 0 && n != size) throw IOException("eksik")
                        s.fsync(out)
                    }
                } finally { h.disconnect() }
                note(c, "Kuruluyor")
                s.commit(PendingIntent.getBroadcast(c, id, Intent(c, UpdateReceiver::class.java),
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT).intentSender)
            }
        } catch (e: Exception) {
            if (id != -1) runCatching { pi.abandonSession(id) }
            note(c, "Güncelleme indirilemedi, yeniden deneyin")
        }
    }

    /** Günlük görev: şarjdayken bakar, uygulama ekranda değilse kurar. */
    fun nightly(c: Context) {
        if (!auto(c)) return
        check(c, true)
        if (!MainActivity.visible) install(c)
    }
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Store.load(c); Updater.note(c, null); PhotoWidget.updateAll(c); SyncJob.watch(c)
            return
        }
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
            PackageInstaller.STATUS_SUCCESS -> Updater.note(c, null)
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val ask = i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                if (MainActivity.visible && ask != null) {
                    Updater.note(c, null)
                    c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } else {
                    // Arka planda pencere açıp telefon sahibini şaşırtma.
                    runCatching { c.packageManager.packageInstaller.abandonSession(i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)) }
                    Updater.note(c, "Yeni sürüm onayınızı bekliyor")
                }
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updater.note(c, "Güncelleme iptal edildi")
            PackageInstaller.STATUS_FAILURE_STORAGE -> Updater.note(c, "Güncelleme için telefonda yer yok")
            else -> Updater.note(c, "Güncelleme kurulamadı")
        }
    }
}
