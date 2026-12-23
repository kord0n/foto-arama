package com.fotoarama.app

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Data
import java.text.Collator
import java.text.Normalizer

data class Contact(
    val key: String, val name: String, val given: String?, val numbers: List<String>,
    val photo: Uri?, val thumb: Uri?, val starred: Boolean,
)

fun fold(s: String): String = Normalizer.normalize(s.lowercase(TR).replace('ı', 'i'), Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "")

private fun digits(n: String) = n.filter { it.isDigit() || it == '*' || it == '#' }.takeLast(10)

fun loadContacts(c: Context): List<Contact> {
    val given = HashMap<Long, String>()
    c.contentResolver.query(Data.CONTENT_URI, arrayOf(Data.CONTACT_ID, StructuredName.GIVEN_NAME),
        "${Data.MIMETYPE}=?", arrayOf(StructuredName.CONTENT_ITEM_TYPE), null)?.use {
        while (it.moveToNext()) it.getString(1)?.takeIf(String::isNotBlank)?.let { g -> given[it.getLong(0)] = g.trim() }
    }
    class Row(val number: String, val rank: Int)
    val rows = LinkedHashMap<Long, MutableList<Row>>()
    val base = HashMap<Long, Contact>()
    c.contentResolver.query(Phone.CONTENT_URI, arrayOf(Phone.CONTACT_ID, Phone.LOOKUP_KEY, Phone.DISPLAY_NAME,
        Phone.NUMBER, Phone.TYPE, Phone.IS_SUPER_PRIMARY, Phone.PHOTO_URI, Phone.PHOTO_THUMBNAIL_URI, Phone.STARRED),
        null, null, null)?.use {
        while (it.moveToNext()) {
            val id = it.getLong(0)
            val num = it.getString(3)?.trim().orEmpty()
            if (num.isEmpty()) continue
            val rank = when { it.getInt(5) != 0 -> 0; it.getInt(4) == Phone.TYPE_MOBILE -> 1; else -> 2 }
            rows.getOrPut(id) { mutableListOf() }.add(Row(num, rank))
            base.getOrPut(id) {
                Contact(it.getString(1) ?: id.toString(), it.getString(2) ?: num, given[id], emptyList(),
                    it.getString(6)?.let(Uri::parse), it.getString(7)?.let(Uri::parse), it.getInt(8) != 0)
            }
        }
    }
    val col = Collator.getInstance(TR)
    return base.map { (id, ct) ->
        ct.copy(numbers = rows.getValue(id).sortedBy { it.rank }.map { it.number }.distinctBy(::digits))
    }.sortedWith { a, b -> col.compare(a.name, b.name) }
}

/** Kısa ad daha büyük yazılır; aynı sayfada iki aynı ad olursa tam ad kullanılır. */
fun toPeople(c: Context, chosen: List<Contact>, existing: List<Person>): List<Person> {
    val shorts = chosen.map { it.given ?: it.name }
    return chosen.mapIndexed { i, ct ->
        val s = shorts[i]
        val clash = shorts.count { it.equals(s, true) } > 1 || existing.any { it.label.equals(s, true) }
        Person(contactKey = ct.key, label = if (clash) ct.name else s, number = ct.numbers.first(),
            photo = ct.photo?.let { Store.importPhoto(c, it) })
    }
}
