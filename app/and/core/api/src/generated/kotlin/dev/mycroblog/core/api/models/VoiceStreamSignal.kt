package dev.mycroblog.core.api.models

import kotlin.String
import kotlin.collections.List
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The data of a `signal` event of a voice chat room stream.
 */
@Serializable
public data class VoiceStreamSignal(
  /**
   * The session that sent the signal.
   */
  @SerialName("from")
  public val from: String,
  /**
   * The kind of a WebRTC signal.
   */
  @SerialName("kind")
  public val kind: VoiceSignalKind,
  /**
   * The session description of an offer or an answer.
   */
  @SerialName("sdp")
  public val sdp: String? = null,
  /**
   * The ICE candidate of a `candidate` that was sent with `candidate`.
   */
  @SerialName("candidate")
  public val candidate: String? = null,
  /**
   * The ICE candidates, in order, of a `candidate` that was sent with `candidates`.
   */
  @SerialName("candidates")
  public val candidates: List<String>? = null,
)
