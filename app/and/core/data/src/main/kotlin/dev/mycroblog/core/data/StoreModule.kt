package dev.mycroblog.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.mycroblog.core.data.auth.KeystoreFiles
import dev.mycroblog.core.data.store.StoreDatabase
import javax.inject.Qualifier
import javax.inject.Singleton

/** The preferences of the reader: the chosen server and the timelines it offers. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ReaderPreferences

/** The accounts signed in to, and which one is shown (not their secrets, which are in the TokenVault). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AccountPreferences

/** The sign-in under way: its server, its `state` and its PKCE verifier. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class SignInPreferences

/**
 * The store and the preferences, one of each for the process (a second DataStore of the same file throws). A test
 * replaces this module, or builds [StoreDatabase] in memory with `Room.inMemoryDatabaseBuilder`.
 */
@Module
@InstallIn(SingletonComponent::class)
object StoreModule {
    @Provides
    @Singleton
    fun pushStore(@ApplicationContext context: Context, scheduler: PushScheduler): PushStore {
        val files = KeystoreFiles(context, "push", PushState.serializer())
        return PushStore(scheduler, { files.read("subscriptions") }, { files.write("subscriptions", it) })
    }

    @Provides
    @Singleton
    fun storeDatabase(@ApplicationContext context: Context): StoreDatabase =
        Room.databaseBuilder<StoreDatabase>(context, "store.db")
            .setDriver(BundledSQLiteDriver())
            // The store is a cache (ADR-0008 §1): a new schema starts it again rather than migrating it.
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()

    @Provides
    @Singleton
    @ReaderPreferences
    fun readerPreferences(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(startAgain) { context.preferencesDataStoreFile("reader") }

    @Provides
    @Singleton
    @AccountPreferences
    fun accountPreferences(@ApplicationContext context: Context): DataStore<Preferences> =
        context.preferencesDataStoreFile("accounts").let { file ->
            PreferenceDataStoreFactory.create(setAsideWhenCorrupt(file)) { file }
        }

    @Provides
    @Singleton
    @SignInPreferences
    fun signInPreferences(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(startAgain) { context.preferencesDataStoreFile("sign_in") }

    /** The reader chooses the server again, or starts the sign-in again. */
    private val startAgain = ReplaceFileCorruptionHandler { emptyPreferences() }
}
