package dev.mycroblog.core.data

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import dev.mycroblog.core.model.SignedInAccount
import java.io.File
import java.io.IOException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * The stored list of accounts, read one entry at a time: an entry this version cannot read hides none of the others,
 * and stays in the list as it is. [readable] is false when the stored text is not a list at all.
 */
internal class StoredAccounts private constructor(
    val accounts: List<SignedInAccount>,
    private val unread: List<JsonElement>,
    val readable: Boolean,
) {
    /** The list to store in place of this one: [changed], and the entries that could not be read. */
    fun replacedBy(changed: List<SignedInAccount>): String {
        val signedInAgain = changed.mapTo(HashSet()) { it.origin to it.id }
        val kept = unread.filterNot { entry ->
            entry is JsonObject && (entry.text("origin") to entry.text("id")) in signedInAgain
        }
        return JsonArray(changed.map { json.encodeToJsonElement(SignedInAccount.serializer(), it) } + kept).toString()
    }

    companion object {
        private val json: Json = storeJson()

        fun read(stored: String?): StoredAccounts {
            if (stored == null) return StoredAccounts(emptyList(), emptyList(), readable = true)
            val entries = try {
                json.parseToJsonElement(stored) as? JsonArray
            } catch (_: SerializationException) {
                null
            } ?: return StoredAccounts(emptyList(), emptyList(), readable = false)
            val unread = mutableListOf<JsonElement>()
            val accounts = entries.mapNotNull { entry ->
                try {
                    json.decodeFromJsonElement(SignedInAccount.serializer(), entry)
                } catch (_: IllegalArgumentException) {
                    unread += entry
                    null
                }
            }
            return StoredAccounts(accounts, unread, readable = true)
        }

        private fun JsonObject.text(name: String): String? = try {
            get(name)?.jsonPrimitive?.contentOrNull
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

/** Starts [file] again when it cannot be read, after keeping a copy of what it held beside it. */
internal fun setAsideWhenCorrupt(file: File) = ReplaceFileCorruptionHandler<Preferences> {
    try {
        file.copyTo(File(file.parentFile, "${file.name}.unreadable-${System.currentTimeMillis()}"))
    } catch (_: IOException) {
        // The device's storage fails: there is nothing left to keep.
    }
    emptyPreferences()
}
