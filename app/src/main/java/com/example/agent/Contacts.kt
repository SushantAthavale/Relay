package com.example.agent

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract

/** Resolves phone numbers to saved device contact names. */
object ContactNames {
    private val cache = HashMap<String, String>()

    fun nameFor(c: Context, number: String): String? {
        if (number.isBlank()) return null
        synchronized(cache) { cache[number]?.let { return it.ifEmpty { null } } }
        val found = try {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            c.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { cur ->
                if (cur.moveToFirst()) cur.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        } catch (_: Exception) { null }
        synchronized(cache) { cache[number] = found.orEmpty() }
        return found
    }

    fun display(c: Context, number: String): String = nameFor(c, number) ?: number

    fun clearCache() { synchronized(cache) { cache.clear() } }
}
