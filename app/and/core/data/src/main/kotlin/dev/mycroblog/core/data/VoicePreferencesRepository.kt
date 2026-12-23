package dev.mycroblog.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.mycroblog.core.model.VoicePreferences
import dev.mycroblog.core.model.VoiceProcessing
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Module
@InstallIn(SingletonComponent::class)
interface VoicePreferencesModule {
    @Binds fun preferences(repository: VoicePreferencesRepository): VoicePreferences
}

class VoicePreferencesRepository @Inject constructor(
    @param:ReaderPreferences private val preferences: DataStore<Preferences>,
) : VoicePreferences {
    override val processing: Flow<VoiceProcessing> =
        preferences.data.map { VoiceProcessing(it[VOLUME] ?: true, it[REDUCTION] ?: true) }.distinctUntilChanged()

    override suspend fun choose(processing: VoiceProcessing) {
        preferences.edit {
            it[VOLUME] = processing.automaticVolume
            it[REDUCTION] = processing.reduction
        }
    }
}

private val VOLUME = booleanPreferencesKey("voice_automatic_volume")
private val REDUCTION = booleanPreferencesKey("voice_reduction")
