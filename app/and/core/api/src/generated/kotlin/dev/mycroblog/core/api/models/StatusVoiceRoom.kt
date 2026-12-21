package dev.mycroblog.core.api.models

import java.util.UUID
import kotlin.Int
import kotlin.String
import kotlin.collections.List
import kotlinx.serialization.Contextual
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The voice chat room of the first link in a status's text to a room of this server
 * (`/voice/{id}` on the server's domain), as the user sees it when the status is read: a room
 * that a start post announces, or one whose link a status shares. Present only for a signed-in
 * user of this server who sees the room; for anyone else it is omitted and the link stays a
 * plain link. It does not change while the status is shown: the streams send no update of it.
 *
 * Clients show it in place of a link card, with its join opening the room's page, and may then
 * leave the trailing link to the room out of the text, as for `card`. `host`, `speakers`, and
 * `participants_count` are present only while the room is open.
 */
@Serializable
public data class StatusVoiceRoom(
  /**
   * The ID of a resource, a UUIDv7 in its canonical string form.
   */
  @Contextual
  @SerialName("id")
  public val id: UUID,
  /**
   * Whether the room is open or ended.
   */
  @SerialName("state")
  public val state: StatusVoiceRoomState,
  /**
   * The name of the room.
   */
  @SerialName("name")
  public val name: String,
  /**
   * The emoji that a voice chat room shows before its name: a Unicode emoji, or a custom emoji
   * of this server with its image. A room whose custom emoji is later disabled or deleted shows
   * no icon.
   */
  @SerialName("icon")
  public val icon: VoiceRoomIcon? = null,
  /**
   * An account, as clients show it.
   */
  @SerialName("host")
  public val host: Account? = null,
  /**
   * Up to three of the room's speakers other than its host, in the order they joined.
   */
  @SerialName("speakers")
  public val speakers: List<Account>? = null,
  /**
   * How many people are in the room, the host included.
   */
  @SerialName("participants_count")
  public val participantsCount: Int? = null,
)
