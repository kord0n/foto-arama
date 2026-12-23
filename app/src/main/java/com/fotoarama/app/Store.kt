package com.fotoarama.app

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

const val PAGE_SIZE = 6
val TR: Locale = Locale.forLanguageTag("tr-TR")

/** Beyaz yazıyla yüksek kontrast veren, birbirinden kolay ayrılan sayfa renkleri. */
val PAGE_COLORS = listOf(
    0xFF0B5D3B, 0xFF123F8C, 0xFF8E1B1B, 0xFF5B2A86, 0xFF7A4100, 0xFF005B66, 0xFF8A1457, 0xFF333333,
).map { it.toInt() }

data class Person(
    val id: String = UUID.randomUUID().toString(),
    val contactKey: String,
    val label: String,
    val number: String,
    val photo: String? = null,
)

data class Page(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val color: Int,
    val people: List<Person> = emptyList(),
)

object Store {
    var pages by mutableStateOf<List<Page>>(emptyList()); private set
    /** Widget eşleşmeleri değişince arayüz yenilensin diye. */
    var widgetTick by mutableIntStateOf(0); private set
    private var loaded = false

    private fun prefs(c: Context) = c.getSharedPreferences("store", Context.MODE_PRIVATE)

    fun load(c: Context) {
        if (loaded) return
        loaded = true
        val arr = JSONArray(prefs(c).getString("pages", "[]"))
        pages = List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val ps = o.getJSONArray("people")
            Page(o.getString("id"), o.getString("title"), o.getInt("color"), List(ps.length()) { j ->
                val p = ps.getJSONObject(j)
                Person(p.getString("id"), p.getString("key"), p.getString("label"), p.getString("number"),
                    if (p.has("photo")) p.getString("photo") else null)
            })
        }
    }

    fun save(c: Context, new: List<Page>) {
        pages = new
        val arr = JSONArray()
        new.forEach { pg ->
            val ps = JSONArray()
            pg.people.forEach { p ->
                ps.put(JSONObject().put("id", p.id).put("key", p.contactKey).put("label", p.label)
                    .put("number", p.number).apply { p.photo?.let { put("photo", it) } })
            }
            arr.put(JSONObject().put("id", pg.id).put("title", pg.title).put("color", pg.color).put("people", ps))
        }
        prefs(c).edit().putString("pages", arr.toString()).commit()
        val used = new.flatMap { it.people }.mapNotNull { it.photo }.toSet()
        photoDir(c).listFiles()?.filter { it.name !in used }?.forEach { it.delete() }
        PhotoWidget.updateAll(c)
    }

    fun update(c: Context, page: Page) = save(c, pages.map { if (it.id == page.id) page else it })
    fun person(id: String) = pages.firstNotNullOfOrNull { pg -> pg.people.find { it.id == id } }
    fun nextColor() = PAGE_COLORS.firstOrNull { c -> pages.none { it.color == c } } ?: PAGE_COLORS[pages.size % PAGE_COLORS.size]

    // Widget <-> sayfa
    fun pageOf(c: Context, widgetId: Int): Page? =
        prefs(c).getString("w_$widgetId", null)?.let { id -> pages.find { it.id == id } }
    fun assign(c: Context, widgetId: Int, pageId: String) {
        prefs(c).edit().putString("w_$widgetId", pageId).commit(); widgetTick++
    }
    fun unassign(c: Context, ids: IntArray) {
        prefs(c).edit().apply { ids.forEach { remove("w_$it") } }.commit(); widgetTick++
    }
    fun placed(c: Context): Set<String> =
        AppWidgetManager.getInstance(c).getAppWidgetIds(ComponentName(c, PhotoWidget::class.java))
            .toList().mapNotNull { pageOf(c, it)?.id }.toSet()

    /** Çift dokunuşu tek arama sayar. */
    fun allowCall(c: Context): Boolean {
        val now = System.currentTimeMillis()
        val since = now - prefs(c).getLong("lastCall", 0)
        if (since in 0..2999) return false
        prefs(c).edit().putLong("lastCall", now).commit()
        return true
    }

    // Fotoğraflar
    private fun photoDir(c: Context) = File(c.filesDir, "photos").apply { mkdirs() }
    fun photoFile(c: Context, name: String) = File(photoDir(c), name)

    fun importPhoto(c: Context, uri: Uri): String? = runCatching {
        val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val k = 720f / minOf(info.size.width, info.size.height)
            if (k < 1) d.setTargetSize((info.size.width * k).toInt(), (info.size.height * k).toInt())
        }
        val name = UUID.randomUUID().toString() + ".jpg"
        photoFile(c, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        name
    }.getOrNull()

    fun bitmap(c: Context, name: String?, minSide: Int): Bitmap? {
        val f = photoFile(c, name ?: return null)
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0) return null
        val full = BitmapFactory.decodeFile(f.path) ?: return null
        val k = minSide.toFloat() / minOf(full.width, full.height)
        val small = if (k < 1) Bitmap.createScaledBitmap(full, (full.width * k).toInt(), (full.height * k).toInt(), true) else full
        // Uzun kenarı sınırla: widget belleği sınırlı.
        val cap = minSide * 3 / 2
        val w = minOf(small.width, cap); val h = minOf(small.height, cap)
        return Bitmap.createBitmap(small, (small.width - w) / 2, (small.height - h) / 2, w, h)
    }
}
