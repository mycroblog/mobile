package dev.mycroblog.core.data

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.mycroblog.core.data.store.StoreDatabase
import dev.mycroblog.core.model.AccountTools
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.InstanceSource
import dev.mycroblog.core.model.MediaFiles
import dev.mycroblog.core.model.Notifications
import dev.mycroblog.core.model.OpenLists
import dev.mycroblog.core.model.ReaderSource
import dev.mycroblog.core.model.SignInSource
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.ThreadLoader
import dev.mycroblog.core.model.ThreadStore
import dev.mycroblog.core.model.TimelineLoader
import dev.mycroblog.core.model.TimelineStore
import dev.mycroblog.core.model.VoiceRooms

/** The app supplies its repositories and sync to the features through the interfaces of :core:model. */
@Module
@InstallIn(SingletonComponent::class)
abstract class ScreenDataModule {
    @Binds
    abstract fun bindAccountTools(source: AccountToolRepository): AccountTools

    @Binds
    abstract fun bindMediaFiles(source: MediaFileRepository): MediaFiles

    @Binds
    abstract fun bindVoice(source: VoiceRepository): VoiceRooms

    @Binds
    abstract fun bindSocials(source: SocialRepository): Socials

    @Binds
    abstract fun bindNotifications(source: NotificationRepository): Notifications

    @Binds
    abstract fun bindAccounts(source: AccountRepository): Accounts

    @Binds
    abstract fun bindInstanceSource(source: InstanceRepository): InstanceSource

    @Binds
    abstract fun bindReaderSource(source: ReaderRepository): ReaderSource

    @Binds
    abstract fun bindSignInSource(source: SignInRepository): SignInSource

    @Binds
    abstract fun bindTimelineStore(source: TimelineRepository): TimelineStore

    @Binds
    abstract fun bindTimelineLoader(source: TimelineSync): TimelineLoader

    @Binds
    abstract fun bindThreadStore(source: ThreadRepository): ThreadStore

    @Binds
    abstract fun bindThreadLoader(source: ThreadSync): ThreadLoader

    companion object {
        @Provides
        fun openLists(database: StoreDatabase): OpenLists = database.timelines().open
    }
}
