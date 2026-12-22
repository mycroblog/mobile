package dev.mycroblog.app

import android.app.Application
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class VoiceHostTest {
    /** The system crashes an app that stops a service which has not come to the foreground. */
    @Test
    fun aServiceThatIsStillStartingIsNotStopped() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val host = AndroidVoiceHost(app)
        val start = launch(start = CoroutineStart.UNDISPATCHED) { host.start("call") }
        assertEquals(VoiceCallService::class.java.name, shadowOf(app).nextStartedService.component?.className)
        host.stop("call")
        assertNull(shadowOf(app).nextStoppedService)
        start.join()
    }
}
