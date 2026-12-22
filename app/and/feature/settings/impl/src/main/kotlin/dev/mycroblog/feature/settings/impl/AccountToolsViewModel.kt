package dev.mycroblog.feature.settings.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.AccountToolFailure
import dev.mycroblog.core.model.AccountTools
import dev.mycroblog.core.model.EmojiChange
import dev.mycroblog.core.model.EmojiRequest
import dev.mycroblog.core.model.EmojiSubmission
import dev.mycroblog.core.model.NoticeChannel
import dev.mycroblog.core.model.NoticeDelivery
import dev.mycroblog.core.model.NoticeKind
import dev.mycroblog.core.model.NoticeRule
import dev.mycroblog.core.model.NoticeSender
import dev.mycroblog.core.model.OwnEmoji
import dev.mycroblog.core.model.OwnEmojiPage
import dev.mycroblog.core.model.PreferenceChange
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ToolPage

/**
 * What the account of [context] manages on its server. Each screen has a ViewModel of its own and uses one of its
 * sections, which reads nothing before the screen asks for it.
 */
@HiltViewModel(assistedFactory = AccountToolsViewModel.Factory::class)
class AccountToolsViewModel @AssistedInject constructor(
    @Assisted private val context: ReaderContext,
    private val tools: AccountTools,
    private val images: EmojiImages,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(context: ReaderContext): AccountToolsViewModel
    }

    private fun <T : Any> section(read: suspend () -> T) = lazy { Section(viewModelScope, read = read) }

    private fun <T : Any> pages(key: (T) -> Any, read: suspend (String?) -> ToolPage<T>) = lazy {
        Section(
            viewModelScope,
            next = { page: ToolPage<T> -> page.next },
            older = { cursor -> read(cursor).let { older -> { page -> page.with(older, key) } } },
            read = { read(null) },
        )
    }

    val preferences by section { tools.preferences(context) }

    fun change(change: PreferenceChange) = preferences.change(change.target, change::applyTo) {
        tools.change(context, change).let { answer -> { _ -> answer } }
    }

    fun submit(change: PreferenceChange) = preferences.submit(change.target) {
        tools.change(context, change).let { answer -> { _ -> answer } }
    }

    val delivery by section { tools.delivery(context) }

    fun deliver(kind: NoticeKind, channel: NoticeChannel, on: Boolean) = delivery.change(
        kind to channel,
        guess = { rows -> rows.map { if (it.kind == kind) it.delivering(channel, on) else it } },
    ) { tools.deliver(context, kind, channel, on).let { answer -> { _ -> answer } } }

    val rules by section { tools.noticeRules(context) }

    fun setRule(sender: NoticeSender, rule: NoticeRule) = rules.change(sender, { it + (sender to rule) }) {
        tools.setNoticeRule(context, sender, rule).let { answer -> { _ -> answer } }
    }

    val retention by section { tools.retention(context) }

    val tags by section { tools.featuredTags(context) }

    fun addTag(tag: String) = tags.submit(NEW) { tags ->
        tools.setFeaturedTags(context, tags + tag).let { answer -> { _ -> answer } }
    }

    fun removeTag(tag: String) = tags.change(tag, { it - tag }) { tags ->
        tools.setFeaturedTags(context, tags - tag).let { answer -> { _ -> answer } }
    }

    val badges by section { tools.badges(context) }

    fun showBadge(id: String, shown: Boolean) {
        val change = { list: List<dev.mycroblog.core.model.ProfileBadge> ->
            list.map { if (it.id == id) it.copy(shown = shown) else it }
        }
        badges.change(id, change) {
            tools.showBadge(context, id, shown)
            change
        }
    }

    val listing by section { tools.listed(context) }

    fun setListed(listed: Boolean) = listing.change(NEW, { listed }) {
        tools.setListed(context, listed).let { answer -> { _ -> answer } }
    }

    val subscriptions by pages(Account::id) { tools.subscriptions(context, it) }

    fun unsubscribe(id: String) = subscriptions.change(id) {
        tools.unsubscribe(context, id)
        val gone = { page: ToolPage<Account> -> page.without(id, Account::id) }
        gone
    }

    val domains by pages({ domain: String -> domain }) { tools.mutedDomains(context, it) }

    fun muteDomain(domain: String) = domains.submit(NEW) {
        val muted = tools.muteDomain(context, domain)
        val added = { page: ToolPage<String> -> page.copy(items = listOf(muted) + (page.items - muted)) }
        added
    }

    fun unmuteDomain(domain: String) = domains.change(domain) {
        tools.unmuteDomain(context, domain)
        val gone = { page: ToolPage<String> -> page.copy(items = page.items - domain) }
        gone
    }

    val aliases by section { tools.aliases(context) }

    val emojis by lazy {
        Section<OwnEmojiPage>(
            viewModelScope,
            next = { it.emojis.next },
            older = { cursor ->
                val older = tools.ownEmojis(context, cursor)
                val add = { page: OwnEmojiPage ->
                    OwnEmojiPage(older.quota, page.emojis.with(older.emojis, OwnEmoji::id))
                }
                add
            },
            read = { tools.ownEmojis(context) },
        )
    }

    fun showEmojiInPicker(emoji: OwnEmoji, shown: Boolean) = emojis.change(
        emoji.id,
        guess = { it.with(emoji.copy(inPicker = shown)) },
    ) { changed(emoji.id, EmojiChange(inPicker = shown)) }

    /** Sends one of the texts of an emoji; its form is that of the emoji. */
    fun changeEmoji(id: String, change: EmojiChange) = emojis.submit(id) { changed(id, change) }

    private suspend fun changed(id: String, change: EmojiChange): (OwnEmojiPage) -> OwnEmojiPage {
        val emoji = tools.changeEmoji(context, id, change)
        return { it.with(emoji) }
    }

    fun deleteEmoji(id: String) = emojis.change(id) {
        tools.deleteEmoji(context, id)
        val gone = { page: OwnEmojiPage -> page.copy(emojis = page.emojis.without(id, OwnEmoji::id)) }
        gone
    }

    /** The largest file the server takes for an emoji; null when it does not tell, and then its answer does. */
    suspend fun emojiImageLimit(): Long? = try {
        tools.emojiImageLimit(context)
    } catch (_: AccountToolFailure) {
        null
    }

    /** Whether the image at [uri] has more than [limit] bytes. One that cannot be read fails when it is sent. */
    suspend fun isLarger(uri: String, limit: Long): Boolean = try {
        images.read(uri).data.size > limit
    } catch (_: AccountToolFailure) {
        false
    }

    /** Asks for a new emoji, or a new image of one, with the image at [uri]. */
    fun submitEmoji(request: EmojiSubmission, uri: String) = emojis.submit(NEW) {
        val image = images.read(uri)
        tools.submitEmoji(context, request, image.data, image.mime)
        val quota = tools.ownEmojis(context).quota
        val counted = { page: OwnEmojiPage -> page.copy(quota = quota) }
        counted
    }

    val requests by pages(EmojiRequest::id) { tools.emojiRequests(context, it) }

    fun withdraw(id: String) = requests.change(id) {
        val request = tools.withdrawEmojiRequest(context, id)
        val replaced = { page: ToolPage<EmojiRequest> -> page.replacing(request, EmojiRequest::id) }
        replaced
    }

    val membership by section { tools.membership(context) }

    val supporters by pages(Account::id) { tools.supporters(context, it) }

    val about by section { tools.about(context) }

    val restrictions by pages(dev.mycroblog.core.model.DomainRestriction::digest) { tools.restrictions(context, it) }

    companion object {
        /** The target of the form that adds an entry to a section. */
        const val NEW = "new"
    }
}

/** What a change is about: only the last change of the same setting counts. */
internal val PreferenceChange.target: Any
    get() = if (this is PreferenceChange.Rule) interaction else this::class

private fun NoticeDelivery.delivering(channel: NoticeChannel, on: Boolean): NoticeDelivery {
    val switch = channels[channel] ?: return this
    return copy(channels = channels + (channel to switch.copy(on = on)))
}

private fun OwnEmojiPage.with(emoji: OwnEmoji) = copy(emojis = emojis.replacing(emoji, OwnEmoji::id))
