package com.fotoarama.app

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews

class PhotoWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) {
        Store.load(c); ids.forEach { m.updateAppWidget(it, build(c, it)) }
    }
    override fun onDeleted(c: Context, ids: IntArray) { Store.load(c); Store.unassign(c, ids) }

    companion object {
        private val ROWS = intArrayOf(R.id.row0, R.id.row1, R.id.row2)

        fun updateAll(c: Context) {
            val m = AppWidgetManager.getInstance(c)
            m.getAppWidgetIds(ComponentName(c, PhotoWidget::class.java)).forEach { m.updateAppWidget(it, build(c, it)) }
        }

        fun build(c: Context, widgetId: Int): RemoteViews {
            val v = RemoteViews(c.packageName, R.layout.widget)
            val page = Store.pageOf(c, widgetId)
            ROWS.forEach { v.removeAllViews(it); v.setViewVisibility(it, View.GONE) }
            if (page == null || page.people.isEmpty()) {
                v.setTextViewText(R.id.title, page?.title ?: "")
                v.setViewVisibility(R.id.empty, View.VISIBLE)
                v.setTextViewText(R.id.empty, if (page == null) "Sayfa seçmek için dokunun" else "Bu sayfada kişi yok")
                val i = if (page == null) Intent(c, PickPageActivity::class.java)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId) else Intent(c, MainActivity::class.java)
                v.setOnClickPendingIntent(R.id.empty, PendingIntent.getActivity(c, widgetId, i,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                return v
            }
            v.setViewVisibility(R.id.empty, View.GONE)
            v.setColorStateList(R.id.root, "setBackgroundTintList", ColorStateList.valueOf(page.color))
            v.setTextViewText(R.id.title, page.title)
            val people = page.people.take(PAGE_SIZE)
            val rows = maxOf(2, (people.size + 1) / 2)
            for (r in 0 until rows) {
                v.setViewVisibility(ROWS[r], View.VISIBLE)
                for (k in 0..1) v.addView(ROWS[r], tile(c, people.getOrNull(r * 2 + k)))
            }
            return v
        }

        private fun tile(c: Context, p: Person?): RemoteViews {
            val t = RemoteViews(c.packageName, R.layout.tile)
            if (p == null) { t.setViewVisibility(R.id.tile, View.INVISIBLE); return t }
            t.setTextViewText(R.id.name, p.label.uppercase(TR))
            t.setTextViewText(R.id.initial, p.label.take(1).uppercase(TR))
            Store.bitmap(c, p.photo, 480)?.let { t.setImageViewBitmap(R.id.photo, it) }
            t.setContentDescription(R.id.tile, "${p.label}, ara")
            val i = Intent(c, CallActivity::class.java).setData(Uri.parse("fotoarama:${p.id}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            t.setOnClickPendingIntent(R.id.tile, PendingIntent.getActivity(c, 0, i,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            return t
        }
    }
}

/** Ana ekrana ekleme onaylanınca hangi sayfanın eklendiğini kaydeder. */
class PinnedReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Store.load(c)
        val id = i.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1)
        val page = i.data?.schemeSpecificPart ?: return
        if (id == -1) return
        Store.assign(c, id, page)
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
