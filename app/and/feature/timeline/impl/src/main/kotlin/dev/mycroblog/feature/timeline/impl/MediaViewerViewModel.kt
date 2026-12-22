package dev.mycroblog.feature.timeline.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ThreadStore
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What the media viewer shows: the post whose media it shows, from the medium [initialIndex]. A post opens its media
 * here only once they are shown, so sensitive media stay hidden until the reader shows them in the list.
 */
data class MediaViewerUiState(
    /** The medium the viewer opened at. */
    val initialIndex: Int,
    /** The post, or null when the store does not hold it ([read] tells whether it was looked up). */
    val post: TimelinePost? = null,
    /** Whether the store was read, so that no post means it is not there. */
    val read: Boolean = false,
)

/** The state of the media viewer of the post of [key], read from the store. */
@HiltViewModel(assistedFactory = MediaViewerViewModel.Factory::class)
class MediaViewerViewModel @AssistedInject constructor(@Assisted key: MediaViewerKey, repository: ThreadStore) :
    ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(key: MediaViewerKey): MediaViewerViewModel
    }

    private val state = MutableStateFlow(MediaViewerUiState(initialIndex = key.index))
    val uiState: StateFlow<MediaViewerUiState> = state.asStateFlow()

    init {
        viewModelScope.launch {
            repository.post(key.context, key.postId).collect { post ->
                state.update { it.copy(post = post?.withArticleImages(), read = true) }
            }
        }
    }
}

/** The post with the images in its article after its cover, as [ArticleBody] counts them. */
private fun TimelinePost.withArticleImages(): TimelinePost {
    val images = post.article?.images.orEmpty()
    return if (images.isEmpty()) this else copy(post = post.copy(media = post.media + images))
}
