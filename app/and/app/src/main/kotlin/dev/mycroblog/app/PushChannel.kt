package dev.mycroblog.app

import androidx.annotation.StringRes

/** The kinds of notifications a person can silence apart from each other in the system's settings. */
enum class PushChannel(val id: String, @param:StringRes val label: Int) {
    MENTIONS("mentions", R.string.push_mentions),
    REACTIONS("reactions", R.string.push_reactions),
    FOLLOWS("follows", R.string.push_follows),
    EVENTS("events", R.string.push_events),
    VOICE("voice", R.string.push_voice),

    /** Also the channel of a message that does not say its type. */
    OTHER("notifications", R.string.push_other),
    ;

    companion object {
        fun of(type: String?): PushChannel = when (type) {
            "mention", "quote", "status", "reply_request", "quote_request" -> MENTIONS

            "reaction", "favourite", "boost", "boost_request" -> REACTIONS

            "follow", "follow_request", "follow_accepted" -> FOLLOWS

            else -> when {
                type?.startsWith("event_") == true -> EVENTS
                type?.startsWith("voice_") == true -> VOICE
                else -> OTHER
            }
        }
    }
}
