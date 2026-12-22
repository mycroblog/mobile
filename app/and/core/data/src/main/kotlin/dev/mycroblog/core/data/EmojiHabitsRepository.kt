package dev.mycroblog.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.mycroblog.core.model.EmojiHabits
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.mostUsed
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Module
@InstallIn(SingletonComponent::class)
interface EmojiHabitsModule {
    @Binds fun habits(repository: EmojiHabitsRepository): EmojiHabits
}

/** The tone is of the device. What an account chose leaves with it. */
class EmojiHabitsRepository @Inject constructor(
    private val accounts: AccountRepository,
    @param:ReaderPreferences private val preferences: DataStore<Preferences>,
) : EmojiHabits {
    override val tone: Flow<Int> = preferences.data.map { it[TONE] ?: 0 }.distinctUntilChanged()

    override suspend fun chooseTone(tone: Int) {
        preferences.edit { it[TONE] = tone }
    }

    override suspend fun frequent(reader: ReaderContext): List<String> =
        accounts.emojiUses(reader).mostUsed(System.currentTimeMillis())

    override suspend fun used(reader: ReaderContext, code: String) =
        accounts.useEmoji(reader, code, System.currentTimeMillis())
}

private val TONE = intPreferencesKey("emoji_tone")
