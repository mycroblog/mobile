package dev.mycroblog.core.api.models

import kotlin.String
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The data of a `reaction` event of a voice chat room stream.
 */
@Serializable
public data class VoiceStreamReaction(
  /**
   * The account ID of the participant who reacted.
   */
  @SerialName("participant")
  public val participant: String,
  /**
   * A Unicode emoji, or the `:shortcode:` of a custom emoji of this server.
   */
  @SerialName("emoji")
  public val emoji: String,
  /**
   * A custom emoji that a text uses. The text has it as `:shortcode:`.
   * An emoji that is disabled or deleted, or whose images come from a domain whose media the
   * instance rejects, is not listed, and its `:shortcode:` stays text. Clients show
   * `static_url` when animations should not play (`prefers-reduced-motion`), and `url`
   * otherwise.
   */
  @SerialName("custom_emoji")
  public val customEmoji: CustomEmoji? = null,
)
