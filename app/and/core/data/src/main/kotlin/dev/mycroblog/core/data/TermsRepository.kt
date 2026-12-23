package dev.mycroblog.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.first

/** The agreement to the terms of use and the privacy policy, which the device remembers so that it is asked once. */
class TermsRepository @Inject constructor(@param:ReaderPreferences private val preferences: DataStore<Preferences>) {
    /** Whether the reader agreed. Storage that cannot be read asks again. */
    suspend fun agreed(): Boolean = try {
        preferences.data.first()[AGREED] == true
    } catch (_: IOException) {
        false
    }

    suspend fun agree() {
        preferences.edit { it[AGREED] = true }
    }
}

private val AGREED = booleanPreferencesKey("terms_agreed")
