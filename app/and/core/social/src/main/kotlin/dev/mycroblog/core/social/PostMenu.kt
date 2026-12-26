package dev.mycroblog.core.social

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.TimelinePost

/**
 * What the menu of a post offers, the same wherever the post is shown. The app provides it to its screens, because some
 * of it belongs to the feature that writes posts, which the lists of the other features do not know.
 */
fun interface PostMenu {
    /** The actions on [item] in groups, the first of which starts with [saving]: quoting it and saving it. */
    @Composable
    fun groups(context: ReaderContext, item: TimelinePost, saving: List<MenuAction>): List<List<MenuAction>>
}

val LocalPostMenu = staticCompositionLocalOf<PostMenu?> { null }

/** The groups of a menu, from the actions that quote and save the post. */
typealias MenuGroups = @Composable (saving: List<MenuAction>) -> List<List<MenuAction>>

/** The menu of [item], or null while a filter hides the post: then only quoting and saving are offered. */
@Composable
fun postMenu(context: ReaderContext, item: TimelinePost, contentOpen: Boolean): MenuGroups? {
    val menu = LocalPostMenu.current
    if (menu == null || (item.post.filterLabel != null && !contentOpen)) return null
    return { saving -> menu.groups(context, item, saving) }
}
