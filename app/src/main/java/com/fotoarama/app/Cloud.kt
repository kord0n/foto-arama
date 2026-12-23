package com.fotoarama.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.text.format.DateUtils
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Web paneliyle uçtan uca şifreli eşitleme. Sunucu (Firestore) yalnızca şifreli baytları görür.
 * Koddan PBKDF2 ile 48 bayt üretilir: ilk 32'si AES anahtarı, son 16'sı tahmin edilemez oda adı.
 *   state/phone    telefon yazar: rehber, sayfaların son hali
 *   state/desired  panel yazar: istenen sayfalar ve sürümü
 *   state/seen     telefon yazar: son bağlantı ve uygulanan sürüm
 *   photos/<özet>  iki taraf da yazar
 */
object Cloud {
    private const val ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ" // Karışan 0 O 1 I yok.
    var tick by mutableIntStateOf(0); private set

    private fun prefs(c: Context) = c.getSharedPreferences("cloud", Context.MODE_PRIVATE)
    fun linked(c: Context) = prefs(c).contains("key")
    fun code(c: Context) = prefs(c).getString("code", "").orEmpty()
    fun project(c: Context) = prefs(c).getString("project", "").orEmpty()
    fun status(c: Context): String {
        prefs(c).getString("error", null)?.let { return it }
        val t = prefs(c).getLong("seen", 0)
        return if (t == 0L) "Henüz bağlanmadı" else "Son bağlantı " + DateUtils.formatDateTime(c, t, DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
    }

    // ---- Şifreleme ----
    private fun derive(code: String): ByteArray = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        .generateSecret(PBEKeySpec(code.toCharArray(), "foto-arama-v1".toByteArray(), 200_000, 384)).encoded
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun sha(vararg b: ByteArray) = MessageDigest.getInstance("SHA-256").run { b.forEach(::update); hex(digest()) }

    private class Room(val base: String, val root: String, val key: ByteArray) {
        fun seal(path: String, data: ByteArray): String {
            val iv = ByteArray(12).also(SecureRandom()::nextBytes)
            val ci = Cipher.getInstance("AES/GCM/NoPadding")
            ci.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            ci.updateAAD(path.toByteArray())
            return Base64.encodeToString(iv + ci.doFinal(data), Base64.NO_WRAP)
        }
        private fun open(path: String, b64: String): ByteArray {
            val b = Base64.decode(b64, Base64.DEFAULT)
            val ci = Cipher.getInstance("AES/GCM/NoPadding")
            ci.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, b, 0, 12))
            ci.updateAAD(path.toByteArray())
            return ci.doFinal(b, 12, b.size - 12)
        }
        private fun http(url: String, body: String?): String? {
            val h = URL(url).openConnection() as HttpURLConnection
            try {
                h.connectTimeout = 15_000; h.readTimeout = 30_000
                if (body != null) {
                    h.requestMethod = "POST"; h.doOutput = true
                    h.setRequestProperty("Content-Type", "application/json")
                    h.outputStream.use { it.write(body.toByteArray()) }
                }
                return when (h.responseCode) {
                    200 -> h.inputStream.use { it.readBytes().decodeToString() }
                    404 -> if (body == null && h.errorStream?.use { it.readBytes().decodeToString() }.orEmpty().contains("Document")) null
                        else throw IOException("Proje ya da Firestore veritabanı bulunamadı")
                    403 -> throw IOException("Firebase izin vermedi. Proje kimliğini ve güvenlik kurallarını denetleyin")
                    429 -> throw IOException("Firebase günlük sınırı doldu")
                    else -> throw IOException("Firebase hatası ${h.responseCode}")
                }
            } finally { h.disconnect() }
        }
        fun get(path: String): ByteArray? = http("$base/$root/$path", null)
            ?.let { open(path, JSONObject(it).getJSONObject("fields").getJSONObject("d").getString("bytesValue")) }
        private fun name(path: String) = "$root/$path".substringAfter("/v1/")
        fun commit(writes: JSONArray) { http("$base/${root.substringBefore("/rooms/")}:commit", JSONObject().put("writes", writes).toString()) }
        fun put(path: String, data: ByteArray) = commit(JSONArray().put(JSONObject().put("update", JSONObject().put("name", name(path))
            .put("fields", JSONObject().put("d", JSONObject().put("bytesValue", seal(path, data)))))))
        fun delete(paths: List<String>) = paths.chunked(100).forEach { l ->
            commit(JSONArray().apply { l.forEach { put(JSONObject().put("delete", name(it))) } })
        }
    }

    private fun room(c: Context): Room? {
        val p = prefs(c)
        val key = Base64.decode(p.getString("key", null) ?: return null, Base64.DEFAULT)
        val pr = project(c)
        // Yalnızca geliştirme sürümünde yerel deneme sunucusuna izin var.
        val local = BuildConfig.DEBUG && pr.startsWith("http://")
        return Room(if (local) "$pr/v1" else "https://firestore.googleapis.com/v1",
            "projects/${if (local) "test" else pr}/databases/(default)/documents/rooms/${p.getString("room", "")}", key)
    }

    // ---- Bağlama ----
    /** Hata metni döner; başarılıysa null. */
    @Synchronized fun link(c: Context, project: String): String? {
        val okName = Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]").matches(project) || BuildConfig.DEBUG && project.startsWith("http://")
        if (!okName) return "Proje kimliği küçük harf, rakam ve tireden oluşur, örneğin anane-foto-1a2b3"
        val rnd = SecureRandom()
        val code = String(CharArray(16) { ALPHABET[rnd.nextInt(32)] })
        val b = derive(code)
        prefs(c).edit().clear().putString("project", project).putString("code", code)
            .putString("key", Base64.encodeToString(b.copyOf(32), Base64.NO_WRAP)).putString("room", hex(b.copyOfRange(32, 48))).commit()
        val err = tick(c)
        if (err != null) { prefs(c).edit().clear().commit(); tick++ }
        SyncJob.watch(c)
        return err
    }

    @Synchronized fun unlink(c: Context): String? {
        val r = room(c) ?: return null
        try {
            val m = photoMap(c)
            val photos = m.keys().asSequence().map { "photos/" + m.getString(it) }.distinct().toList()
            r.delete(listOf("state/phone", "state/desired", "state/seen") + photos)
        } catch (e: Exception) { return "Buluttaki veriler silinemedi, internet varken yeniden deneyin. " + e.message.orEmpty() }
        prefs(c).edit().clear().commit(); tick++
        SyncJob.watch(c)
        return null
    }

    // ---- Eşitleme ----
    /** Rehberi işler, webdeki yeni sayfaları alır, telefonun son halini gönderir. Hata metni ya da null. */
    @Synchronized fun tick(c: Context): String? {
        Store.sync(c)
        val r = room(c) ?: return null
        val err = try {
            pull(c, r); applyEdits(c, r); push(c, r)
            prefs(c).edit().putLong("seen", System.currentTimeMillis()).commit()
            null
        } catch (e: javax.crypto.AEADBadTagException) { "Buluttaki veri bu kodla açılamadı"
        } catch (e: IOException) { e.message?.takeIf { it.startsWith("Fire") || it.startsWith("Proje") } ?: "İnternete bağlanılamadı"
        } catch (e: Exception) { "Eşitleme hatası: ${e.javaClass.simpleName}" }
        prefs(c).edit().putString("error", err).commit()
        tick++
        return err
    }

    /** Fotoğraf kaynağı (rehber adresi ya da dosya) -> buluttaki özet. */
    private fun photoMap(c: Context) = JSONObject(prefs(c).getString("map", "{}")!!)
    private fun remember(c: Context, src: String, hash: String) =
        prefs(c).edit().putString("map", photoMap(c).put(src, hash).toString()).commit()

    private fun pull(c: Context, r: Room) {
        val raw = r.get("state/desired") ?: return
        val d = JSONObject(raw.decodeToString())
        val rev = d.getLong("rev")
        if (rev <= prefs(c).getLong("rev", 0)) return
        val map = photoMap(c)
        val local = Store.pages.flatMap { it.people }.associateBy { it.id }
        val pages = d.getJSONArray("pages").objects().take(50).map { o ->
            Page(o.getString("id"), o.getString("title").take(30), o.getJSONArray("people").objects().take(100).map { p ->
                val old = local[p.getString("id")]
                val number = p.getString("number").filter { it.isDigit() || it in "+*#() -" }.take(32)
                val base = Person(p.getString("id"), p.getString("k"), p.getString("label").take(24), number,
                    autoLabel = p.getBoolean("auto"), autoNumber = p.getBoolean("numAuto"))
                when {
                    p.optBoolean("custom") && !p.isNull("ph") -> {
                        val hash = p.getString("ph").also { require(Regex("[0-9a-f]{32}").matches(it)) }
                        val same = old?.photo?.takeIf { map.optString(it) == hash }
                        base.copy(photo = same ?: fetch(c, r, hash), photoSrc = CUSTOM)
                    }
                    // Rehber fotoğrafı: aynı kişiyse eldekini koru, yeniyse eşitleme rehberden alır.
                    old != null && old.photoSrc != CUSTOM && old.contactKey == base.contactKey -> base.copy(photo = old.photo, photoSrc = old.photoSrc)
                    else -> base
                }
            }, if (o.isNull("group")) null else o.getString("group"), o.getBoolean("big"))
        }
        // Rehber değişiklikleri izin gelene kadar telefonda bekler.
        val edits = edits(c)
        d.optJSONObject("edits")?.let { e -> e.keys().forEach { k -> edits.put(k, merged(edits.optJSONObject(k), e.getJSONObject(k))) } }
        Store.save(c, pages)
        prefs(c).edit().putString("edits", edits.toString()).putLong("rev", rev).remove("failed").commit()
        if (edits.length() == 0 || !canWrite(c)) Store.sync(c)
    }

    fun canWrite(c: Context) = c.checkSelfPermission(Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED
    private fun edits(c: Context) = JSONObject(prefs(c).getString("edits", "{}")!!)
    private fun merged(old: JSONObject?, new: JSONObject) = (old ?: JSONObject()).apply { new.keys().forEach { put(it, new.get(it)) } }

    /** Panelden gelen ad ve fotoğrafı telefon rehberine yazar. Rehbere yazılan kişinin anahtarı değişebilir. */
    private fun applyEdits(c: Context, r: Room) {
        val all = edits(c)
        if (all.length() == 0 || !canWrite(c)) return
        val failed = JSONArray(prefs(c).getString("failed", "[]"))
        for (k in all.keys().asSequence().toList()) {
            val e = all.getJSONObject(k)
            val name = e.optString("name").trim().take(80).ifEmpty { null }
            val photo = e.optString("ph").ifEmpty { null }?.let { h ->
                require(Regex("[0-9a-f]{32}").matches(h))
                Store.photoFile(c, fetch(c, r, h)).readBytes()
            }
            val now = runCatching { BookWriter.write(c, k, e.optString("num"), name, photo) }.getOrNull()
            if (now == null) failed.put(name ?: e.optString("was"))
            else if (now != k) Store.save(c, Store.pages.map { pg -> pg.copy(people = pg.people.map { if (it.contactKey == k) it.copy(contactKey = now) else it }) })
            all.remove(k)
            prefs(c).edit().putString("edits", all.toString()).putString("failed", failed.toString()).commit()
        }
        Store.sync(c)
    }

    private fun fetch(c: Context, r: Room, hash: String): String {
        val name = "$hash.jpg"
        val f: File = Store.photoFile(c, name)
        if (!f.exists()) f.writeBytes(r.get("photos/$hash") ?: throw IOException("Firebase'de fotoğraf eksik"))
        f.setLastModified(System.currentTimeMillis())
        remember(c, name, hash)
        return name
    }

    private fun upload(c: Context, r: Room, src: String, bmp: () -> Bitmap?): String? {
        photoMap(c).optString(src).takeIf { it.isNotEmpty() }?.let { return it }
        val out = ByteArrayOutputStream()
        (bmp() ?: return null).compress(Bitmap.CompressFormat.JPEG, 82, out)
        val bytes = out.toByteArray()
        val hash = sha(r.key, bytes).take(32)
        r.put("photos/$hash", bytes)
        remember(c, src, hash)
        return hash
    }

    private fun push(c: Context, r: Room) {
        val book = loadBook(c) ?: return
        val contacts = JSONArray()
        book.contacts.forEach { ct ->
            val ph = ct.photo?.let { u -> upload(c, r, u.toString()) { contactBitmap(c, u) } }
            contacts.put(JSONObject().put("k", ct.key).put("n", ct.name).put("s", ct.short).put("nums", JSONArray(ct.numbers)).putOpt("ph", ph))
        }
        val groups = JSONArray()
        book.groups.forEach { g -> groups.put(JSONObject().put("t", g.title).put("m", JSONArray(g.members.map { it.key }))) }
        val pages = JSONArray()
        Store.pages.forEach { pg ->
            val people = JSONArray()
            pg.people.forEach { p ->
                val custom = p.photoSrc == CUSTOM && p.photo != null
                val ph = if (custom) upload(c, r, p.photo!!) { Store.square(c, p.photo, 480) } else null
                people.put(JSONObject().put("id", p.id).put("k", p.contactKey).put("label", p.label).put("auto", p.autoLabel)
                    .put("number", p.number).put("numAuto", p.autoNumber).put("custom", custom).putOpt("ph", ph))
            }
            pages.put(JSONObject().put("id", pg.id).put("title", pg.title).put("big", pg.big).put("people", people).putOpt("group", pg.group))
        }
        val rev = prefs(c).getLong("rev", 0)
        val state = JSONObject().put("v", 1).put("rev", rev).put("contacts", contacts).put("groups", groups).put("pages", pages)
            .put("placed", JSONArray(Store.placed(c).sorted())).put("app", BuildConfig.VERSION_NAME)
            .put("write", canWrite(c)).put("edits", edits(c).length()).put("failed", JSONArray(prefs(c).getString("failed", "[]"))).toString().toByteArray()
        val h = sha(state)
        if (h != prefs(c).getString("sent", null)) { r.put("state/phone", state); prefs(c).edit().putString("sent", h).commit() }
        r.put("state/seen", JSONObject().put("t", System.currentTimeMillis()).put("rev", rev).put("h", h).toString().toByteArray())
    }

    private fun contactBitmap(c: Context, u: Uri): Bitmap? {
        val f = Store.importPhoto(c, u) ?: return null
        return try { Store.square(c, f, 360) } finally { Store.photoFile(c, f).delete() }
    }

    private fun JSONArray.objects() = List(length()) { getJSONObject(it) }
}
