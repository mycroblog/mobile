package dev.mycroblog.core.api.models

import java.net.URI
import kotlin.String
import kotlin.collections.List
import kotlinx.serialization.Contextual
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A hashtag of a status.
 */
@Serializable
public data class StatusTag(
  /**
   * The hashtag as written, without `#`.
   */
  @SerialName("name")
  public val name: String,
  /**
   * The hashtag's page.
   */
  @Contextual
  @SerialName("url")
  public val url: URI,
  /**
   * The addresses of the links in the `content` of a status from another server that are this
   * hashtag, each exactly as its `href` there, which leads to the hashtag on that server. A client
   * opens a link with one of them as the hashtag's page here (`url`). Omitted when there are none,
   * as for a status of this server, whose links are `url`, and for one the server
   * received before it kept them.
   */
  @SerialName("links")
  public val links: List<String>? = null,
)
