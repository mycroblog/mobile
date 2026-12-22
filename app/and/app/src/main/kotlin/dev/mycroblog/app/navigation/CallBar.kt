package dev.mycroblog.app.navigation

import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import dev.mycroblog.feature.voice.api.VoiceRoomKey

/**
 * Whether the bar of a call shows, for the account [caller] in [room]: under every screen of every account but the
 * room's own, which has the controls itself, and the media viewer, which keeps the whole window. [room] is null
 * without a call.
 */
internal fun showsCallBar(caller: ReaderContext?, room: String?, reader: ReaderContext?, top: NavKey?): Boolean = when {
    room == null || top is MediaViewerKey -> false
    top is VoiceRoomKey -> top.roomId != room || caller != reader
    else -> true
}
