package com.fotoarama.app

import android.content.ContentProviderOperation as Op
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.AggregationExceptions
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Photo
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts

/** Telefon rehberindeki kişinin adını ve fotoğrafını değiştirir. */
object BookWriter {
    /** Kişinin yeni rehber anahtarı; kişi yoksa ya da kaydı salt okunursa null. */
    fun write(c: Context, key: String, number: String, name: String?, photo: ByteArray?): String? {
        val r = c.contentResolver
        val id = contactId(r, key, number) ?: return null
        val raws = ArrayList<Pair<Long, String?>>()
        r.query(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID, RawContacts.ACCOUNT_TYPE), "${RawContacts.CONTACT_ID}=? AND ${RawContacts.DELETED}=0",
            arrayOf(id.toString()), null)?.use { while (it.moveToNext()) raws += it.getLong(0) to it.getString(1) }
        // WhatsApp gibi uygulamaların kendi kopyaları salt okunurdur; hesap türünün yazmaya izin verip vermediğine bak.
        val readOnly = ContentResolver.getSyncAdapterTypes()
            .filter { it.authority == ContactsContract.AUTHORITY && !it.supportsUploading() }.map { it.accountType }.toSet()
        val mine = raws.filter { it.second !in readOnly }.map { it.first }
        if (mine.isEmpty()) return null
        val ops = ArrayList<Op>()
        // Ad değişince aynı kişinin kopyaları birbirinden ayrılmasın.
        raws.map { it.first }.filter { it != mine[0] }.forEach {
            ops += Op.newUpdate(AggregationExceptions.CONTENT_URI).withValue(AggregationExceptions.TYPE, AggregationExceptions.TYPE_KEEP_TOGETHER)
                .withValue(AggregationExceptions.RAW_CONTACT_ID1, mine[0]).withValue(AggregationExceptions.RAW_CONTACT_ID2, it).build()
        }
        mine.forEach { raw ->
            if (name != null) ops += upsert(r, raw, StructuredName.CONTENT_ITEM_TYPE).withValue(StructuredName.DISPLAY_NAME, name).build()
            if (photo != null) ops += upsert(r, raw, Photo.CONTENT_ITEM_TYPE).withValue(Photo.PHOTO, photo)
                .withValue(Data.IS_SUPER_PRIMARY, if (raw == mine[0]) 1 else 0).build()
        }
        r.applyBatch(ContactsContract.AUTHORITY, ops)
        val now = r.query(ContentUris.withAppendedId(RawContacts.CONTENT_URI, mine[0]), arrayOf(RawContacts.CONTACT_ID), null, null, null)
            ?.use { if (it.moveToFirst()) it.getLong(0) else null } ?: return key
        return r.query(ContentUris.withAppendedId(Contacts.CONTENT_URI, now), arrayOf(Contacts.LOOKUP_KEY), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: key
    }

    private fun upsert(r: ContentResolver, raw: Long, mime: String): Op.Builder {
        val row = r.query(Data.CONTENT_URI, arrayOf(Data._ID), "${Data.RAW_CONTACT_ID}=? AND ${Data.MIMETYPE}=?", arrayOf(raw.toString(), mime), null)
            ?.use { if (it.moveToFirst()) it.getLong(0) else null }
        return if (row != null) Op.newUpdate(ContentUris.withAppendedId(Data.CONTENT_URI, row))
        else Op.newInsert(Data.CONTENT_URI).withValue(Data.RAW_CONTACT_ID, raw).withValue(Data.MIMETYPE, mime)
    }

    private fun contactId(r: ContentResolver, key: String, number: String): Long? {
        var byNumber: Long? = null
        r.query(Phone.CONTENT_URI, arrayOf(Phone.CONTACT_ID, Phone.LOOKUP_KEY, Phone.NUMBER), null, null, null)?.use {
            while (it.moveToNext()) {
                if (it.getString(1) == key) return it.getLong(0)
                if (byNumber == null && digits(it.getString(2).orEmpty()) == digits(number)) byNumber = it.getLong(0)
            }
        }
        if (byNumber != null) return byNumber
        return Contacts.lookupContact(r, Uri.withAppendedPath(Contacts.CONTENT_LOOKUP_URI, Uri.encode(key)))?.let(ContentUris::parseId)
    }
}
