package dev.mycroblog.core.data

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.mycroblog.core.api.client.AccountsClient
import dev.mycroblog.core.api.client.InstanceClient
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.PreferencesClient
import dev.mycroblog.core.api.client.StatusesClient
import dev.mycroblog.core.api.models.InstanceArticleAuthoring
import dev.mycroblog.core.api.models.InteractionPolicy
import dev.mycroblog.core.api.models.Permission
import dev.mycroblog.core.api.models.Visibility
import dev.mycroblog.core.api.queryValue
import dev.mycroblog.core.model.ArticleDraft
import dev.mycroblog.core.model.ComposerSource
import dev.mycroblog.core.model.DraftPolicy
import dev.mycroblog.core.model.EventPoll
import dev.mycroblog.core.model.PickerEmoji
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.PostingDefaults
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.core.model.newPostLanguage
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

@Module
@InstallIn(SingletonComponent::class)
interface ComposerModule {
    @Binds fun composer(repository: ComposerRepository): ComposerSource
}

private fun InteractionPolicy.draft() = DraftPolicy(reply.model(), announce.model(), quote.model())
private fun Visibility.model() = PostVisibility.entries.find { it.name == name }
private fun <T> NetworkResult<T>.value() = (this as? NetworkResult.Success)?.data

class ComposerRepository @Inject constructor(
    private val accounts: AccountRepository,
    private val engine: HttpClientEngine,
) : ComposerSource {
    private suspend fun <T> request(reader: ReaderContext, block: suspend (HttpClient) -> T) =
        withContext(Dispatchers.IO) {
            authorizedClient(engine, checkNotNull(accounts.session(reader))).use { block(it) }
        }

    override suspend fun cached(reader: ReaderContext) = resolved(observed(reader))

    private suspend fun observed(reader: ReaderContext) = accounts.posting(reader) ?: PostingDefaults()

    private fun resolved(defaults: PostingDefaults) =
        defaults.copy(language = defaults.newPostLanguage(accounts.deviceLocale()))

    override suspend fun defaults(reader: ReaderContext): PostingDefaults {
        val cached = observed(reader)
        val latest = request(reader) { client ->
            coroutineScope {
                val credentials = async { AccountsClient(client).verifyAccountCredentials().value() }
                val instance = async { InstanceClient(client).getInstance().value() }
                val prefs = PreferencesClient(client).getPreferences().value()
                val me = credentials.await()
                val server = instance.await()
                val limits = server?.limits
                val policy = me?.posting
                val choices = policy?.visibilities?.mapNotNull { it.model() }?.ifEmpty { null } ?: cached.audiences
                val visibility = prefs?.defaultVisibility?.model() ?: cached.visibility
                PostingDefaults(
                    visibility = when {
                        visibility in choices -> visibility

                        visibility == PostVisibility.LOCAL && PostVisibility.PRIVATE in choices ->
                            PostVisibility.PRIVATE

                        else -> policy?.visibilityCeiling?.model() ?: choices.last()
                    },
                    audiences = choices,
                    language = prefs?.defaultPostLanguage ?: cached.language,
                    policy = prefs?.defaultInteractionPolicy?.draft() ?: cached.policy,
                    requireDescriptions = (limits?.requireMediaDescription ?: cached.requireDescriptions) ||
                        (prefs?.requireMediaDescription ?: cached.requireDescriptions),
                    maxCharacters = limits?.maxPostCharacters ?: cached.maxCharacters,
                    canWriteArticle = when (server?.articleAuthoring) {
                        InstanceArticleAuthoring.EVERYONE -> true

                        InstanceArticleAuthoring.PERMISSION ->
                            Permission.CREATE_ARTICLES in
                                me?.permissions.orEmpty()

                        else -> cached.canWriteArticle
                    },
                    zone = if (prefs ==
                        null
                    ) {
                        cached.zone
                    } else {
                        prefs.timeZone.takeUnless { prefs.timeZoneFollowsBrowser }
                    },
                    minMinutes = limits?.drafts?.scheduledPostMinLeadMinutes ?: cached.minMinutes,
                    maxDays = limits?.drafts?.scheduledPostMaxLeadDays ?: cached.maxDays,
                )
            }
        }
        if (latest != cached) accounts.cachePosting(reader, latest)
        return resolved(latest)
    }

    override suspend fun emoji(reader: ReaderContext) = request(reader) { client ->
        InstanceClient(client).listCustomEmojis().socialResult().items.map {
            PickerEmoji(":${it.shortcode}:", it.url.toString(), it.category, it.aliases, it.staticUrl.toString())
        }
    }

    override suspend fun target(reader: ReaderContext, id: String?, uri: String?): TimelinePost? =
        request(reader) { client ->
            val api = StatusesClient(client)
            when {
                id != null -> runCatching { UUID.fromString(id) }.getOrNull()?.let { api.getStatus(it).value() }
                uri != null -> api.lookupStatus(queryValue(uri)).value()
                else -> null
            }?.takeUnless { it.account.unavailable == true }?.toTimelinePost()?.takeIf { item ->
                if (item.author.id == reader.accountId) return@takeIf true
                val people = AccountsClient(client)
                val account = UUID.fromString(item.author.id)
                val relation = people.getRelationships(listOf(account)).value()?.items?.find { it.id == account }
                    ?: return@takeIf false
                if (relation.muting == true || relation.blocking == true) return@takeIf false
                val address = item.author.handle?.drop(1) ?: return@takeIf false
                if ('@' in address) {
                    val domain = address.substringAfterLast('@').lowercase()
                    var cursor: String? = null
                    val seen = mutableSetOf<String>()
                    do {
                        val page =
                            people.listDomainMutes(cursor = cursor?.let(::queryValue)).value() ?: return@takeIf false
                        if (page.items.any {
                                domain == it.domain.lowercase() || domain.endsWith("." + it.domain.lowercase())
                            }
                        ) {
                            return@takeIf false
                        }
                        cursor = page.nextCursor
                        if (cursor != null && !seen.add(cursor)) return@takeIf false
                    } while (cursor != null)
                }
                true
            }
        }

    override suspend fun redraft(reader: ReaderContext, id: String): Pair<String?, PostDraft> = request(reader) {
        val api = StatusesClient(it)
        val uuid = UUID.fromString(id)
        val current = api.getStatus(uuid).socialResult()
        require(current.account.id.toString() == reader.accountId)
        require((current.omittedMediaCount ?: 0) == 0 && current.boost == null)
        val source = api.getStatusSource(uuid).socialResult()
        val article = source.article
        // An article that this app read as a post would come back without its title.
        require((current.article == null) == (article == null))
        val board = current.eventBoard?.eventId?.toString()
        val draft = PostDraft(
            text = source.text,
            spoilerText = source.spoilerText,
            language = source.language,
            visibility = checkNotNull(current.visibility.model()),
            sensitive = current.sensitive,
            media = if (article ==
                null
            ) {
                current.mediaAttachments.map { item -> item.draft() }
            } else {
                article.cover(current)
            },
            eventId = board,
            article = article?.let { a -> ArticleDraft(a.title, a.summary, a.tags.joinToString(" ")) },
            quotedStatusId = current.quote?.quotedStatus?.id?.toString(),
            // The board of an event decides who may answer.
            policy = current.interactionPolicy?.draft().takeIf { board == null },
            poll = current.poll?.let { p ->
                val duration = p.expiresAt?.minus(current.createdAt)?.inWholeSeconds ?: 86400L
                EventPoll(
                    p.options.map { option -> option.title },
                    duration.coerceIn(300, 2592000).toInt(),
                    p.multiple,
                    p.votersCount == null,
                )
            },
        )
        current.inReplyToId?.toString() to draft
    }
}
