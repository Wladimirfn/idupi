package com.idupi.app.data.phone.contacts

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

/**
 * Optional Android Contacts source for `contacts` and `message` (agent direct
 * actions T3).
 *
 * Requires READ_CONTACTS; without it the call is a silent empty list, so the
 * chat-title source still works. Contacts are read from the Contacts table so a
 * person with no number still appears (`phone` 0); the number is looked up from
 * the phone table when it exists, because the WhatsApp link needs it.
 */
class AndroidContacts(private val context: Context) {

    fun candidates(limit: Int = MAX_CONTACTS): List<ContactCandidate> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }
        val phoneById = phoneNumbersById()
        val byName = LinkedHashMap<String, ContactCandidate>()
        val projection = arrayOf(
            ContactsContract.Contacts._ID,
            ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
            ContactsContract.Contacts.HAS_PHONE_NUMBER,
        )
        val cursor = runCatching {
            context.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} ASC",
            )
        }.getOrNull() ?: return emptyList()

        cursor.use {
            val idIndex = it.getColumnIndex(ContactsContract.Contacts._ID)
            val nameIndex = it.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
            val hasPhoneIndex = it.getColumnIndex(ContactsContract.Contacts.HAS_PHONE_NUMBER)
            if (idIndex < 0 || nameIndex < 0) return emptyList()
            while (it.moveToNext() && byName.size < limit) {
                val name = it.getString(nameIndex)?.trim().orEmpty()
                if (name.isEmpty()) continue
                val key = ContactMatcher.normalize(name)
                if (key.isEmpty()) continue
                val hasPhone = hasPhoneIndex >= 0 && it.getInt(hasPhoneIndex) > 0
                val number = if (hasPhone) phoneById[it.getString(idIndex)].orEmpty() else ""
                val candidate = ContactCandidate(
                    name = name,
                    sources = setOf(ContactMatcher.SOURCE_CONTACTS),
                    phoneNumber = number.takeIf { value -> value.isNotBlank() },
                )
                val existing = byName[key]
                // Duplicate display names keep the row that carries a number.
                byName[key] = when {
                    existing == null -> candidate
                    existing.phoneNumber == null && candidate.phoneNumber != null -> candidate
                    else -> existing
                }
            }
        }
        return byName.values.toList()
    }

    /** First usable number per contact id; no permission check (caller did it). */
    private fun phoneNumbersById(): Map<String, String> {
        val numbers = mutableMapOf<String, String>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
        val cursor = runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                null,
            )
        }.getOrNull() ?: return numbers
        cursor.use {
            val idIndex = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
            val numberIndex = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            if (idIndex < 0 || numberIndex < 0) return numbers
            while (it.moveToNext()) {
                val id = it.getString(idIndex) ?: continue
                val number = it.getString(numberIndex)?.trim().orEmpty()
                if (number.isNotEmpty()) numbers.putIfAbsent(id, number)
            }
        }
        return numbers
    }

    private companion object {
        const val MAX_CONTACTS = 500
    }
}
