package dev.mycroblog.core.api.models

import java.util.UUID
import kotlin.collections.List
import kotlinx.serialization.Contextual
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The notifications that one request dismisses or marks read.
 */
@Serializable
public data class NotificationIdsRequest(
  /**
   * The IDs of the notifications; an ID given twice counts once.
   */
  @SerialName("ids")
  public val ids: List<@Contextual UUID>,
)
