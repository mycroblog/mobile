package dev.mycroblog.core.api.models

import kotlin.collections.List
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The server's default order of the navigation, the instance setting `navigation_order`, for
 * readers whose device holds no order of their own and for visitors. Every place
 * is in one of the two lists, once: a place the setting leaves out joins the end of `menu`. The
 * lists include the places this server does not offer now (a timeline that is off, voice rooms
 * while off, no funding meter); clients leave those out.
 */
@Serializable
public data class InstanceNavigation(
  /**
   * The places before the divider, in order.
   */
  @SerialName("bar")
  public val bar: List<NavigationPlace>,
  /**
   * The places after the divider ("from here, in the menu"), in order.
   */
  @SerialName("menu")
  public val menu: List<NavigationPlace>,
)
