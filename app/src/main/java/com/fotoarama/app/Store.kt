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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

val TR: Locale = Locale.forLanguageTag("tr-TR")
const val CUSTOM = "custom"

data class Person(
    val id: String = UUID.randomUUID().toString(),
    val contactKey: String,
    val label: String,
    val number: String,
    val photo: String? = null,
    /** Fotoğrafın geldiği rehber adresi; CUSTOM ise elle seçilmiştir ve eşitleme dokunmaz. */
    val photoSrc: String? = null,
    /** Ad rehberden geliyorsa true; elle değiştirilince eşitleme dokunmaz. */
    val autoLabel: Boolean = true,
    /** false ise numara webden yazılmıştır; eşitleme dokunmaz. */
    val autoNumber: Boolean = true,
)

data class Page(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val people: List<Person> = emptyList(),
    /** Rehber grubunun (Google'da etiket) adı; elle kurulan sayfada null. */
    val group: String? = null,
    val big: Boolean = false,
) {
    val cap get() = if (big) 4 else 6
    val parts get() = maxOf(1, (people.size + cap - 1) / cap)
    fun part(n: Int) = people.drop(n * cap).take(cap)
    fun slot(n: Int) = "$id~$n"
}

object Store {
    var pages by mutableStateOf<List<Page>>(emptyList()); private set
    var widgetTick by mutableIntStateOf(0); private set
    var lastSync by mutableLongStateOf(0L); private set
    private var loaded = false

    private fun prefs(c: Context) = c.getSharedPreferences("store", Context.MODE_PRIVATE)
    private fun JSONObject.str(k: String) = if (has(k)) getString(k) else null

    @Synchronized fun load(c: Context) {
        if (loaded) return
        loaded = true
        lastSync = prefs(c).getLong("lastSync", 0)
        val arr = JSONArray(prefs(c).getString("pages", "[]"))
        pages = List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val ps = o.getJSONArray("people")
            Page(o.getString("id"), o.getString("title"), List(ps.length()) { j ->
                val p = ps.getJSONObject(j)
                // 1.0 kayıtlarında kaynak bilgisi yok: kullanıcının seçtiği ad ve fotoğrafı koru.
                Person(p.getString("id"), p.getString("key"), p.getString("label"), p.getString("number"), p.str("photo"),
                    p.str("src") ?: if (p.has("photo")) CUSTOM else null, p.optBoolean("auto", false), p.optBoolean("autoNum", true))
            }, o.str("group"), o.optBoolean("big", false))
        }
    }

    @Synchronized fun save(c: Context, new: List<Page>) {
        pages = new
        val arr = JSONArray()
        new.forEach { pg ->
            val ps = JSONArray()
            pg.people.forEach { p ->
                ps.put(JSONObject().put("id", p.id).put("key", p.contactKey).put("label", p.label).put("number", p.number)
                    .put("auto", p.autoLabel).put("autoNum", p.autoNumber).putOpt("photo", p.photo).putOpt("src", p.photoSrc))
            }
            arr.put(JSONObject().put("id", pg.id).put("title", pg.title).put("people", ps).put("big", pg.big).putOpt("group", pg.group))
        }
        prefs(c).edit().putString("pages", arr.toString()).commit()
        val used = new.flatMap { it.people }.mapNotNull { it.photo }.toSet()
        val old = System.currentTimeMillis() - 3_600_000 // Henüz kaydedilmemiş yeni fotoğrafları silme.
        photoDir(c).listFiles()?.filter { it.name !in used && it.lastModified() < old }?.forEach { it.delete() }
        PhotoWidget.updateAll(c)
    }

    @Synchronized fun edit(c: Context, id: String, f: (Page) -> Page) = save(c, pages.map { if (it.id == id) f(it) else it })
    fun person(id: String) = pages.firstNotNullOfOrNull { pg -> pg.people.find { it.id == id } }

    /** Rehberdeki son hali sayfalara işler. Rehber okunamazsa hiçbir şeyi değiştirmez. */
    fun sync(c: Context) {
        load(c)
        val book = runCatching { loadBook(c) }.getOrNull() ?: return
        synchronized(this) {
            val new = pages.map { merge(c, it, book) }
            lastSync = System.currentTimeMillis()
            prefs(c).edit().putLong("lastSync", lastSync).commit()
            if (new != pages) save(c, new)
        }
    }

    private fun merge(c: Context, pg: Page, book: Book): Page {
        val members = pg.group?.let { g -> book.groups.find { it.title == g }?.members }.orEmpty()
        val taken = HashSet<String>()
        val kept = pg.people.mapNotNull { p ->
            if (p.contactKey.isEmpty()) return@mapNotNull p // Webden eklenen, rehberde olmayan kişi.
            // Kişi başka hesaba taşınınca anahtarı değişir; o zaman numaradan bul.
            val pool = if (members.isNotEmpty()) members else book.contacts
            val ct = pool.find { it.key == p.contactKey } ?: pool.find { x -> x.numbers.any { digits(it) == digits(p.number) } }
            when {
                ct == null -> if (members.isNotEmpty()) null else p // Grup boş ya da kayıpsa son hali koru.
                !taken.add(ct.key) -> null
                else -> refresh(c, p, ct)
            }
        }
        val added = toPeople(c, members.filter { it.key !in taken })
        return pg.copy(people = fixNames(kept + added, book))
    }

    private fun refresh(c: Context, p: Person, ct: Contact): Person {
        val number = if (!p.autoNumber) p.number else ct.numbers.find { digits(it) == digits(p.number) } ?: ct.numbers.first()
        val src = ct.photo?.toString()
        val base = p.copy(contactKey = ct.key, number = number, label = if (p.autoLabel) ct.short else p.label)
        if (p.photoSrc == CUSTOM || p.photoSrc == src) return base
        if (src == null) return base.copy(photo = null, photoSrc = null)
        val file = importPhoto(c, ct.photo) ?: return base
        return base.copy(photo = file, photoSrc = src)
    }

    // Widget <-> sayfa parçası ("sayfa~0")
    private fun slotOf(c: Context, w: Int): Pair<Page, Int>? {
        val s = prefs(c).getString("w_$w", null) ?: return null
        val page = pages.find { it.id == s.substringBefore('~') } ?: return null
        return page to (s.substringAfter('~', "0").toIntOrNull() ?: 0)
    }
    fun shown(c: Context, w: Int) = slotOf(c, w)
    fun assign(c: Context, w: Int, slot: String) { prefs(c).edit().putString("w_$w", slot).commit(); widgetTick++ }
    fun unassign(c: Context, ids: IntArray) {
        prefs(c).edit().apply { ids.forEach { remove("w_$it") } }.commit(); widgetTick++
    }
    fun placed(c: Context): Set<String> =
        AppWidgetManager.getInstance(c).getAppWidgetIds(ComponentName(c, PhotoWidget::class.java))
            .toList().mapNotNull { slotOf(c, it)?.let { (p, n) -> p.slot(n) } }.toSet()

    /** Çift dokunuşu tek arama sayar. */
    fun allowCall(c: Context): Boolean {
        val now = System.currentTimeMillis()
        if (now - prefs(c).getLong("lastCall", 0) in 0..2999) return false
        prefs(c).edit().putLong("lastCall", now).commit()
        return true
    }

    // Fotoğraflar
    fun photoFile(c: Context, name: String) = File(photoDir(c), name)
    private fun photoDir(c: Context) = File(c.filesDir, "photos").apply { mkdirs() }

    fun importPhoto(c: Context, uri: Uri): String? = runCatching {
        val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val k = 720f / minOf(info.size.width, info.size.height)
            if (k < 1) d.setTargetSize((info.size.width * k).toInt(), (info.size.height * k).toInt())
        }
        val name = UUID.randomUUID().toString() + ".jpg"
        File(photoDir(c), name).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        name
    }.getOrNull()

    /** Kare kırpılmış fotoğraf. */
    fun square(c: Context, name: String?, side: Int): Bitmap? {
        val b = BitmapFactory.decodeFile(File(photoDir(c), name ?: return null).path) ?: return null
        val s = minOf(b.width, b.height)
        // Dikey fotoğraflarda yüz genelde ortanın üstündedir.
        val sq = Bitmap.createBitmap(b, (b.width - s) / 2, (b.height - s) / 4, s, s)
        return if (s > side) Bitmap.createScaledBitmap(sq, side, side, true) else sq
    }
}
