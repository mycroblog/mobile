package dev.mycroblog.core.social

import androidx.compose.runtime.Composable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import dev.mycroblog.core.designsystem.RowDialog
import dev.mycroblog.core.designsystem.rowDialogKind
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ReportTarget
import dev.mycroblog.core.model.SocialAction
import kotlinx.serialization.Serializable

/** The reaction to choose for a post, and the one the reader has [chosen] before. */
@Serializable
internal data class Reacting(val context: ReaderContext, val post: String, val chosen: String?)

@Serializable
internal data class MutingServer(val context: ReaderContext, val host: String)

@Serializable
internal data class Reporting(val context: ReaderContext, val target: ReportTarget)

internal val ReactionPicker = rowDialogKind<Reacting>("react")
internal val ServerMuteQuestion = rowDialogKind<MutingServer>("mute server")
internal val ReportForm = rowDialogKind<Reporting>("report")

/** What the posts and the people of any screen open over it. */
@Composable
fun SocialDialogs() {
    RowDialog(ReactionPicker) { about, close ->
        val model = hiltViewModel<SocialViewModel>()
        EmojiDialog(about.context, close) { code ->
            model.act(
                about.context,
                if (code.trim(':') == about.chosen) {
                    SocialAction(ActionKind.UNREACT, about.post)
                } else {
                    SocialAction(ActionKind.REACT, about.post, code)
                },
            )
        }
    }
    RowDialog(ServerMuteQuestion) { about, close -> ServerMuteQuestion(about.context, about.host, close) }
    RowDialog(ReportForm) { about, close -> ReportForm(about.context, about.target, close) }
}
