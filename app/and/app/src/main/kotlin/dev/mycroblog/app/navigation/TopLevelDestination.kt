package dev.mycroblog.app.navigation

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Mail
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Savings
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VolunteerActivism
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Headset
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VolunteerActivism
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.app.R
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.feature.bookmarks.api.BookmarksKey
import dev.mycroblog.feature.events.api.EventsKey
import dev.mycroblog.feature.messages.api.MessagesKey
import dev.mycroblog.feature.notifications.api.NotificationsKey
import dev.mycroblog.feature.profile.api.ProfileFeedKey
import dev.mycroblog.feature.profile.api.ProfileKey
import dev.mycroblog.feature.search.api.SearchKey
import dev.mycroblog.feature.settings.api.SettingsKey
import dev.mycroblog.feature.timeline.api.FederatedTimelineKey
import dev.mycroblog.feature.timeline.api.HomeTimelineKey
import dev.mycroblog.feature.timeline.api.LocalTimelineKey
import dev.mycroblog.feature.voice.api.VoiceKey
import kotlinx.serialization.Serializable

@Serializable
data object SupportersKey : NavKey

@Serializable
data object FundingKey : NavKey

@Serializable
data object NavigationEditorKey : NavKey

/** Stable destination identities, independent of server order, layout and availability. */
enum class TopLevelDestination(
    val key: NavKey,
    @param:StringRes val label: Int,
    val selectedIcon: ImageVector,
    val icon: ImageVector,
) {
    HOME(HomeTimelineKey, R.string.destination_home, Icons.Filled.Home, Icons.Outlined.Home),
    LOCAL(LocalTimelineKey, R.string.destination_local, Icons.Filled.Groups, Icons.Outlined.Groups),
    FEDERATED(
        FederatedTimelineKey,
        R.string.destination_federated,
        Icons.Filled.Public,
        Icons.Outlined.Public,
    ),
    NOTIFICATIONS(
        NotificationsKey,
        R.string.destination_notifications,
        Icons.Filled.Notifications,
        Icons.Outlined.Notifications,
    ),
    SEARCH(SearchKey, R.string.destination_search, Icons.Filled.Search, Icons.Outlined.Search),
    MESSAGES(MessagesKey, R.string.destination_messages, Icons.Filled.Mail, Icons.Outlined.Mail),
    PROFILE(ProfileKey, R.string.destination_profile, Icons.Filled.Person, Icons.Outlined.Person),
    BOOKMARKS(
        BookmarksKey,
        R.string.destination_bookmarks,
        Icons.Filled.Bookmark,
        Icons.Outlined.BookmarkBorder,
    ),
    EVENTS(EventsKey, R.string.destination_events, Icons.Filled.Event, Icons.Outlined.Event),
    VOICE(VoiceKey, R.string.destination_voice, Icons.Filled.Headset, Icons.Outlined.Headset),
    SETTINGS(SettingsKey, R.string.destination_settings, Icons.Filled.Settings, Icons.Outlined.Settings),
    FAVOURITES(
        ProfileFeedKey(SocialKind.FAVOURITES, topLevel = true),
        R.string.destination_favourites,
        Icons.Filled.Favorite,
        Icons.Outlined.Favorite,
    ),
    LISTS(
        ProfileFeedKey(SocialKind.LISTS, topLevel = true),
        R.string.destination_lists,
        Icons.AutoMirrored.Filled.List,
        Icons.AutoMirrored.Outlined.List,
    ),
    ANNOUNCEMENTS(
        ProfileFeedKey(SocialKind.ANNOUNCEMENTS, topLevel = true),
        R.string.destination_announcements,
        Icons.Filled.Campaign,
        Icons.Outlined.Campaign,
    ),
    SUPPORTERS(
        SupportersKey,
        R.string.destination_supporters,
        Icons.Filled.VolunteerActivism,
        Icons.Outlined.VolunteerActivism,
    ),
    FUNDING(FundingKey, R.string.destination_funding, Icons.Filled.Savings, Icons.Outlined.Savings),
    ;

    val place: String
        get() = when (this) {
            MESSAGES -> "direct_messages"
            VOICE -> "voice_rooms"
            else -> name.lowercase()
        }
}
