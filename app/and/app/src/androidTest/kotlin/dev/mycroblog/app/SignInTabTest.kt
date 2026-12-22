package dev.mycroblog.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SignInTabTest {
    /** An intent without a package goes to the installed PWA of the server, which keeps the redirect (#86). */
    @Test
    fun theSignInPageOpensInTheBrowserAndNotInThePwaOfTheServer() {
        val tab = signInTab("com.example.browser")

        assertEquals("com.example.browser", tab.intent.`package`)
        assertTrue(tab.isEphemeralBrowsingEnabled)
    }
}
