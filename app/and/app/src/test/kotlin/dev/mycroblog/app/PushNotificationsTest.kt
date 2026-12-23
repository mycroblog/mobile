package dev.mycroblog.app

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PushNotificationsTest {
    private val app = RuntimeEnvironment.getApplication()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val shown get() = manager.activeNotifications.map { it.tag }.toSet()

    private fun show(tag: String, id: String?) = manager.notify(
        tag,
        1,
        Notification.Builder(app, "mentions").setSmallIcon(R.drawable.ic_push)
            .addExtras(Bundle().apply { putString(PushNotifications.NOTIFICATION, id) }).build(),
    )

    @Test
    fun whatWasReadLeavesAndTheSummaryGoesWithTheLastOne() {
        show("one/a", "a")
        show("one/b", "b")
        show("one/random", null)
        show("one/summary", null)
        show("two/a", "a")
        val notifications = PushNotifications(app)

        notifications.read("one") { it == "a" }
        assertEquals(setOf("one/b", "one/random", "one/summary", "two/a"), shown)

        manager.cancel("one/random", 1)
        notifications.read("one") { true }
        assertEquals(setOf("two/a"), shown)
    }
}
