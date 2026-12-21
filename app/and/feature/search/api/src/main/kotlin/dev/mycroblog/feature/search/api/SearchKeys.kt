package dev.mycroblog.feature.search.api

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** The search. */
@Serializable
data object SearchKey : NavKey

@Serializable
data class HashtagKey(val name: String) : NavKey
