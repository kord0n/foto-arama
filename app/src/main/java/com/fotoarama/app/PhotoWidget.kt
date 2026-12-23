package com.fotoarama.app

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

private val TONES = intArrayOf(0xFF5F7482.toInt(), 0xFF7D6A57.toInt(), 0xFF63745A.toInt(), 0xFF7B6264.toInt(), 0xFF646077.toInt())
fun toneOf(label: String) = TONES[abs(label.hashCode() % TONES.size)]

/** Uygulama simgesi biçiminde (köşesi yumuşak kare) fotoğraf; fotoğraf yoksa baş harf. */
fun iconBitmap(photo: Bitmap?, label: String, side: Int): Bitmap {
    val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
    val cv = Canvas(out)
    val h = side / 2f
    val shape = Path().apply {
        for (i in 0 until 180) {
            val t = Math.toRadians(i * 2.0)
            val x = h + h * sign(cos(t)).toFloat() * abs(cos(t)).pow(2 / 4.6).toFloat()
            val y = h + h * sign(sin(t)).toFloat() * abs(sin(t)).pow(2 / 4.6).toFloat()
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }
    val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    if (photo != null) {
        p.shader = BitmapShader(photo, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale(side / photo.width.toFloat(), side / photo.height.toFloat()) })
        }
        // Parlamayı azaltmak için hafifçe kıs.
        p.colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setScale(.93f, .93f, .93f, 1f) })
        cv.drawPath(shape, p)
    } else {
        p.color = toneOf(label); cv.drawPath(shape, p)
        p.color = 0xFFF0E9DA.toInt(); p.textSize = side * .5f; p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.create(Typeface.DEFAULT, 600, false)
        cv.drawText(label.take(1).uppercase(TR), h, h - (p.ascent() + p.descent()) / 2, p)
    }
    return out
}

class PhotoWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) {
        Store.load(c); ids.forEach { m.updateAppWidget(it, build(c, it)) }
        SyncJob.watch(c)
        val done = goAsync()
        thread { try { Store.sync(c) } finally { done.finish() } }
    }
    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, o: Bundle) {
        Store.load(c); m.updateAppWidget(id, build(c, id))
    }
    override fun onDeleted(c: Context, ids: IntArray) { Store.load(c); Store.unassign(c, ids) }

    companion object {
        private val ROWS = intArrayOf(R.id.row0, R.id.row1, R.id.row2)

        fun updateAll(c: Context) {
            val m = AppWidgetManager.getInstance(c)
            m.getAppWidgetIds(ComponentName(c, PhotoWidget::class.java)).forEach { m.updateAppWidget(it, build(c, it)) }
        }

        private fun lightWallpaper(c: Context) = runCatching {
            val col = WallpaperManager.getInstance(c).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
            col != null && col.colorHints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT != 0
        }.getOrDefault(false)

        fun build(c: Context, widgetId: Int): RemoteViews {
            val v = RemoteViews(c.packageName, R.layout.widget)
            val (page, part) = Store.shown(c, widgetId) ?: (null to 0)
            val people = page?.part(part).orEmpty()
            // Krem yazı her duvar kâğıdında okunsun: arkada hafif koyu zemin, açık renkli kâğıtta daha koyusu.
            v.setInt(R.id.root, "setBackgroundResource", if (lightWallpaper(c)) R.drawable.widget_bg else R.drawable.widget_bg_soft)
            ROWS.forEach { v.removeAllViews(it); v.setViewVisibility(it, View.GONE) }
            v.setTextViewText(R.id.title, page?.title.orEmpty())
            if (people.isEmpty()) {
                v.setViewVisibility(R.id.empty, View.VISIBLE)
                v.setTextViewText(R.id.empty, if (page == null) "Sayfa seçmek için dokunun" else "Bu sayfada kişi yok")
                val i = if (page == null) Intent(c, PickPageActivity::class.java)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId) else Intent(c, MainActivity::class.java)
                v.setOnClickPendingIntent(R.id.empty, PendingIntent.getActivity(c, widgetId, i,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                return v
            }
            v.setViewVisibility(R.id.empty, View.GONE)
            val big = page!!.big
            val rows = page.cap / 2
            val o = AppWidgetManager.getInstance(c).getAppWidgetOptions(widgetId)
            val w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).takeIf { it > 0 } ?: 330
            val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).takeIf { it > 0 } ?: 520
            // Kare: enden ve boydan hangisi darsa ona göre.
            val name = if (big) 56 else 40
            val side = minOf((w - 8) / 2f - 10, (h - 44f) / rows - name - 6).coerceAtLeast(48f)
            val gap = (((h - 44f) / rows - name - side) / 2).coerceIn(2f, 24f)
            val px = c.resources.displayMetrics.density
            for (r in 0 until rows) {
                if (r * 2 >= people.size) break
                v.setViewVisibility(ROWS[r], View.VISIBLE)
                v.setViewPadding(ROWS[r], 0, (gap * px).toInt(), 0, 0)
                for (k in 0..1) v.addView(ROWS[r], tile(c, people.getOrNull(r * 2 + k), big, side))
            }
            return v
        }

        private fun tile(c: Context, p: Person?, big: Boolean, side: Float): RemoteViews {
            val t = RemoteViews(c.packageName, if (big) R.layout.tile_big else R.layout.tile)
            t.setViewLayoutWidth(R.id.photo, side, TypedValue.COMPLEX_UNIT_DIP)
            t.setViewLayoutHeight(R.id.photo, side, TypedValue.COMPLEX_UNIT_DIP)
            if (p == null) { t.setViewVisibility(R.id.tile, View.INVISIBLE); return t }
            t.setTextViewText(R.id.name, p.label)
            t.setImageViewBitmap(R.id.photo, iconBitmap(Store.square(c, p.photo, 440), p.label, 440))
            t.setContentDescription(R.id.tile, "${p.label}, ara")
            val i = Intent(c, CallActivity::class.java).setData(Uri.parse("fotoarama:${p.id}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            t.setOnClickPendingIntent(R.id.tile, PendingIntent.getActivity(c, 0, i,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            return t
        }
    }
}

/** Rehber değişince çalışır, sayfaları yeniler ve yeniden beklemeye geçer. */
class SyncJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        thread {
            try { if (p.jobId == UPDATE) Updater.nightly(applicationContext) else Cloud.tick(applicationContext) } finally {
                jobFinished(p, false)
                if (p.jobId == WATCH) watch(applicationContext)
            }
        }
        return true
    }
    override fun onStopJob(p: JobParameters): Boolean { if (p.jobId == WATCH) watch(applicationContext); return false }

    companion object {
        private const val WATCH = 1
        private const val POLL = 2
        private const val UPDATE = 3

        private fun nightly(c: Context) {
            val js = c.getSystemService(JobScheduler::class.java)
            if (js.getPendingJob(UPDATE) == null) js.schedule(JobInfo.Builder(UPDATE, ComponentName(c, SyncJob::class.java))
                .setPeriodic(24 * 3_600_000L).setRequiresCharging(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build())
        }

        /** Webdeki değişikliği yoklar; Android'in izin verdiği en kısa aralık 15 dakikadır. */
        private fun poll(c: Context) {
            val js = c.getSystemService(JobScheduler::class.java)
            if (!Cloud.linked(c)) js.cancel(POLL)
            else if (js.getPendingJob(POLL) == null) js.schedule(JobInfo.Builder(POLL, ComponentName(c, SyncJob::class.java))
                .setPeriodic(15 * 60_000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build())
        }

        fun watch(c: Context) {
            poll(c); nightly(c)
            val uri = JobInfo.TriggerContentUri(ContactsContract.AUTHORITY_URI, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS)
            c.getSystemService(JobScheduler::class.java).schedule(
                JobInfo.Builder(WATCH, ComponentName(c, SyncJob::class.java)).addTriggerContentUri(uri)
                    .setTriggerContentUpdateDelay(3_000).setTriggerContentMaxDelay(30_000).build())
        }
    }
}

/** Ana ekrana ekleme onaylanınca hangi sayfanın eklendiğini kaydeder. */
class PinnedReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Store.load(c)
        val id = i.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1)
        val slot = i.data?.schemeSpecificPart ?: return
        if (id == -1) return
        Store.assign(c, id, slot)
        AppWidgetManager.getInstance(c).updateAppWidget(id, PhotoWidget.build(c, id))
    }
}

/** Görünmez: numarayı telefonun kendi arama ekranına verir ve kapanır. */
class CallActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.load(this)
        val p = intent.data?.schemeSpecificPart?.let(Store::person)
        if (p != null && Store.allowCall(this)) {
            val ok = checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
            runCatching {
                startActivity(Intent(if (ok) Intent.ACTION_CALL else Intent.ACTION_DIAL, Uri.fromParts("tel", p.number, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        finish()
    }
}
