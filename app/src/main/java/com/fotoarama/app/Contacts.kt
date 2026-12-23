package com.fotoarama.app

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.GroupMembership
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.Groups
import java.text.Collator
import java.text.Normalizer

data class Contact(
    val key: String, val name: String, val short: String, val numbers: List<String>,
    val photo: Uri?, val thumb: Uri?,
)
data class Group(val title: String, val members: List<Contact>)
data class Book(val contacts: List<Contact>, val groups: List<Group>)

fun fold(s: String): String = Normalizer.normalize(s.lowercase(TR).replace('ı', 'i'), Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "")

fun digits(n: String) = n.filter { it.isDigit() || it == '*' || it == '#' }.takeLast(10)

/** Tüm hesaplardaki (telefon, Samsung, Google) numaralı kişiler ve gruplar. Rehber okunamazsa null. */
fun loadBook(c: Context): Book? {
    val r = c.contentResolver
    val given = HashMap<Long, String>()
    r.query(Data.CONTENT_URI, arrayOf(Data.CONTACT_ID, StructuredName.GIVEN_NAME),
        "${Data.MIMETYPE}=?", arrayOf(StructuredName.CONTENT_ITEM_TYPE), null)?.use {
        while (it.moveToNext()) it.getString(1)?.takeIf(String::isNotBlank)?.let { g -> given[it.getLong(0)] = g.trim() }
    }
    val rows = LinkedHashMap<Long, MutableList<Pair<Int, String>>>()
    val base = HashMap<Long, Contact>()
    (r.query(Phone.CONTENT_URI, arrayOf(Phone.CONTACT_ID, Phone.LOOKUP_KEY, Phone.DISPLAY_NAME,
        Phone.NUMBER, Phone.TYPE, Phone.IS_SUPER_PRIMARY, Phone.PHOTO_URI, Phone.PHOTO_THUMBNAIL_URI),
        null, null, null) ?: return null).use {
        while (it.moveToNext()) {
            val id = it.getLong(0)
            val num = it.getString(3)?.trim().orEmpty()
            if (digits(num).isEmpty()) continue
            val rank = when { it.getInt(5) != 0 -> 0; it.getInt(4) == Phone.TYPE_MOBILE -> 1; else -> 2 }
            rows.getOrPut(id) { mutableListOf() }.add(rank to num)
            base.getOrPut(id) {
                val name = it.getString(2) ?: num
                Contact(it.getString(1) ?: id.toString(), name, given[id] ?: name, emptyList(),
                    it.getString(6)?.let(Uri::parse), it.getString(7)?.let(Uri::parse))
            }
        }
    }
    val col = Collator.getInstance(TR)
    val byId = base.mapValues { (id, ct) ->
        ct.copy(numbers = rows.getValue(id).sortedBy { it.first }.map { it.second }.distinctBy(::digits))
    }
    val order = Comparator<Contact> { a, b -> col.compare(a.name, b.name) }

    val titles = HashMap<Long, String>()
    r.query(Groups.CONTENT_URI, arrayOf(Groups._ID, Groups.TITLE, Groups.SYSTEM_ID),
        "${Groups.DELETED}=0 AND ${Groups.AUTO_ADD}=0 AND ${Groups.FAVORITES}=0", null, null)?.use {
        while (it.moveToNext()) {
            // "Contacts": Google'ın herkesi içeren sistem grubu.
            if (it.getString(2) == "Contacts") continue
            it.getString(1)?.trim()?.takeIf(String::isNotEmpty)?.let { t -> titles[it.getLong(0)] = t }
        }
    }
    val members = HashMap<String, LinkedHashSet<Long>>()
    r.query(Data.CONTENT_URI, arrayOf(Data.CONTACT_ID, GroupMembership.GROUP_ROW_ID),
        "${Data.MIMETYPE}=?", arrayOf(GroupMembership.CONTENT_ITEM_TYPE), null)?.use {
        while (it.moveToNext()) titles[it.getLong(1)]?.let { t -> members.getOrPut(t) { linkedSetOf() }.add(it.getLong(0)) }
    }
    val groups = members.map { (t, ids) -> Group(t, ids.mapNotNull(byId::get).sortedWith(order)) }
        .filter { it.members.isNotEmpty() }.sortedWith { a, b -> col.compare(a.title, b.title) }
    return Book(byId.values.sortedWith(order), groups)
}

fun toPeople(c: Context, chosen: List<Contact>) = chosen.map { ct ->
    val file = ct.photo?.let { Store.importPhoto(c, it) }
    Person(contactKey = ct.key, label = ct.short, number = ct.numbers.first(), photo = file,
        photoSrc = if (file != null) ct.photo.toString() else null)
}

/** Kısa ad daha iri yazılır; aynı sayfada iki aynı ad varsa tam ad kullanılır. */
fun fixNames(people: List<Person>, book: Book): List<Person> {
    val n = people.groupingBy { it.label.lowercase(TR) }.eachCount()
    return people.map { p ->
        if (!p.autoLabel || n[p.label.lowercase(TR)] == 1) p
        else p.copy(label = book.contacts.find { it.key == p.contactKey }?.name ?: p.label)
    }
}
