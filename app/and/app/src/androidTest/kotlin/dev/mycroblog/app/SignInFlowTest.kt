package dev.mycroblog.app

import android.Manifest
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dev.mycroblog.app.debug.DebugSignIn
import dev.mycroblog.core.data.AccountRepository
import dev.mycroblog.core.data.auth.KeystoreTokenVault
import dev.mycroblog.core.designsystem.R as DesignR
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.SignInResult
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.social.R as SocialR
import dev.mycroblog.feature.notifications.impl.R as NotificationsR
import dev.mycroblog.feature.settings.impl.R as SettingsR
import dev.mycroblog.feature.timeline.impl.R as TimelineR
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Two accounts on two servers are added, each keeps its own back stacks when the person switches between them, one
 * is signed out and leaves nothing of it on the device (ADR-0007 §6), and the other's sign-in ends on the server, so
 * that Home asks to sign in again (ADR-0007 §4).
 *
 * The browser's part of a sign-in cannot run here: the test gets the tokens of the app's own client from the local my
 * (task my:up) through my's HTML screens ([HeadlessMy]), and gives them to the debug sign-in seam, which adds the
 * account as a sign-in does. The two servers are two origins of the one local my: `myLocalUrl`
 * (`http://localhost:PORT`, through adb reverse) and `myUrl` (`http://10.0.2.2:PORT`, the emulator's address of the
 * host's loopback). Each person signs in once per run (my's rate limits), so the steps are one test.
 */
@RunWith(AndroidJUnit4::class)
class SignInFlowTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val arguments = InstrumentationRegistry.getArguments()
    private val myUrl: String = arguments.getString("myUrl") ?: "http://10.0.2.2:8790"
    private val myLocalUrl: String = arguments.getString("myLocalUrl") ?: "http://localhost:8790"

    private val context: Context get() = compose.activity.applicationContext

    private fun string(@StringRes id: Int, vararg arguments: Any): String = compose.activity.getString(id, *arguments)

    private fun screen(): String = compose.onRoot().printToString(maxDepth = Int.MAX_VALUE)

    private fun waitFor(matcher: SemanticsMatcher, what: String, timeoutMillis: Long = 30_000) {
        try {
            compose.waitUntil(timeoutMillis) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("$what did not show in ${timeoutMillis / 1000} s; the screen:\n${screen()}", e)
        }
    }

    private fun waitForNone(matcher: SemanticsMatcher, what: String, timeoutMillis: Long = 10_000) {
        try {
            compose.waitUntil(timeoutMillis) { compose.onAllNodes(matcher).fetchSemanticsNodes().isEmpty() }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("$what still shows after ${timeoutMillis / 1000} s; the screen:\n${screen()}", e)
        }
    }

    private fun shows(matcher: SemanticsMatcher, timeoutMillis: Long = 0): Boolean = try {
        compose.waitUntil(timeoutMillis) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        true
    } catch (_: androidx.compose.ui.test.ComposeTimeoutException) {
        false
    }

    /**
     * A node whose text or content description is [expected], or contains it with [substring], once the marks that
     * isolate a handle's direction in it (U+2066 to U+2069) are removed.
     */
    private fun showing(expected: String, substring: Boolean = false): SemanticsMatcher {
        val isolates = Regex("[\u2066-\u2069]")
        fun matches(text: String): Boolean =
            text.replace(isolates, "").let { if (substring) expected in it else it == expected }
        return SemanticsMatcher("shows \"$expected\"") { node ->
            val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            texts.any(::matches)
        }
    }

    /**
     * Whether [condition] holds within [timeoutMillis], asked once a second: a condition that asks my is not to spend
     * my's rate limits, which the app's requests share.
     */
    private fun eventually(timeoutMillis: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (true) {
            if (condition()) return true
            if (System.currentTimeMillis() >= deadline) return false
            Thread.sleep(1_000)
        }
    }

    /** A node whose click action is labelled [label], as a screen reader announces it. */
    private fun hasClickLabel(label: String) = SemanticsMatcher("has the click label \"$label\"") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == label
    }

    /** Opens the top-level destination [label]: in the navigation bar or, when the bar has no room for it, in More. */
    private fun open(@StringRes label: Int) {
        val destination = hasText(string(label)) and hasClickAction()
        if (!shows(destination, 3_000)) {
            compose.onNode(hasText(string(R.string.destination_more)) and hasClickAction()).performClick()
        }
        // More shows what its back stack holds: the list of its destinations, or the one opened from it before.
        waitFor(hasText(string(label)), "the destination ${string(label)}")
        if (shows(destination)) compose.onAllNodes(destination).onFirst().performClick()
    }

    private val accounts: AccountRepository
        get() = EntryPointAccessors.fromApplication(context, DebugSignIn.Accounts::class.java).accounts()

    private fun signIn(origin: String, tokens: HeadlessMy.Tokens): SignedInAccount {
        val result = runBlocking { DebugSignIn.signIn(context, origin, tokens.accessToken, tokens.refreshToken) }
        return (result as? SignInResult.SignedIn)?.account
            ?: throw AssertionError("the debug sign-in at $origin answered $result")
    }

    private fun signedInAs(account: SignedInAccount) =
        showing(string(TimelineR.string.home_signed_in_message, account.handle))

    private fun openSwitcher() {
        open(R.string.destination_home)
        val avatar = hasTestTag("switch-account")
        waitFor(avatar, "the account switcher on Home")
        compose.onNode(avatar).performClick()
    }

    private fun switchTo(account: SignedInAccount, alreadyOpen: Boolean = false) {
        if (!alreadyOpen) openSwitcher()
        val row = hasText(account.handle, substring = true) and hasClickAction()
        waitFor(row, "the account ${account.handle} in the account switcher")
        compose.onAllNodes(row).onFirst().performClick()
        open(R.string.destination_home)
        waitFor(signedInAs(account), "Home of ${account.handle}")
    }

    private val threadTitle get() = hasText(string(TimelineR.string.thread_title))
    private val openThread get() = hasClickLabel(string(DesignR.string.post_open_thread))

    /**
     * The files of the app's data that hold any of [texts], with the text each holds: a database by the values of its
     * tables (its write-ahead log keeps the bytes of deleted rows until a checkpoint), any other file by its bytes.
     */
    private fun filesHolding(texts: List<String>): List<String> {
        val dataDir = File(context.applicationInfo.dataDir)
        val databases = context.databaseList().map { context.getDatabasePath(it) }.toSet()
        val logs = databases.flatMap { db -> listOf("-wal", "-shm", "-journal").map { File("${db.path}$it") } }
        return dataDir.walkTopDown().filter { it.isFile && it.canRead() && it !in logs }.flatMap { file ->
            val held = if (file in databases) databaseTexts(file) else file.readBytes().toString(Charsets.ISO_8859_1)
            texts.filter { it in held }.map { "${file.relativeTo(dataDir)}: $it" }
        }.toList()
    }

    /** Every value of every table of the database [file], as text. */
    private fun databaseTexts(file: File): String =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
            buildString {
                for (table in tables) {
                    db.rawQuery("SELECT * FROM \"$table\"", null).use { cursor ->
                        while (cursor.moveToNext()) {
                            for (column in 0 until cursor.columnCount) {
                                when (cursor.getType(column)) {
                                    Cursor.FIELD_TYPE_NULL -> Unit
                                    Cursor.FIELD_TYPE_BLOB -> append(cursor.getBlob(column).toString(Charsets.UTF_8))
                                    else -> append(cursor.getString(column))
                                }
                                append('\n')
                            }
                        }
                    }
                }
            }
        }

    /** The person stays in Notifications while another account mentions them. */
    private fun receiveMention(reader: SignedInAccount, my: HeadlessMy, token: String, marker: String) {
        open(R.string.destination_notifications)
        val text = "A live mention $marker"
        val mention = my.changePost(token, text = "@layla $text")
        try {
            val row = showing(text, substring = true) and hasClickAction()
            waitFor(row, "a mention without refreshing")
            waitFor(showing(string(SocialR.string.notice_mention, "").trim(), substring = true), "what happened")
            compose.onAllNodes(row).onFirst().performScrollTo().performClick()
            waitFor(threadTitle, "the mentioned post")
            waitFor(showing(text, substring = true), "the mention in the thread")
            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            waitFor(row, "the notification list again")
            waitForNone(
                row and showing(string(NotificationsR.string.notifications_unread), substring = true),
                "unread marker",
            )
            open(R.string.destination_home)
            waitFor(signedInAs(reader), "Home before opening the system notification")
            val entry = EntryPointAccessors.fromApplication(context, DebugSignIn.Accounts::class.java)
            val notification = runBlocking {
                entry.notifications().items(reader.context).first().single { it.post?.post?.id == mention }
            }
            entry.pendingPush().tap.value = PushTap(reader.context, notification.id)
            waitFor(threadTitle, "the thread reached from the system notification")
            waitFor(showing(text, substring = true), "the exact post after opening the alert")
            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            waitFor(row, "Back from a system notification returns to Notifications")
            open(R.string.destination_home)
        } finally {
            my.changePost(token, mention)
        }
    }

    /** Save an edit, publish it from the editor, then reply to the actual post in its thread. */
    private fun publishAndReply(marker: String) {
        val body = "My new post $marker"
        val reply = "My reply $marker"
        fun click(@StringRes id: Int) {
            val button = hasText(string(id)) and hasClickAction()
            waitFor(button, string(id))
            compose.onAllNodes(button).onFirst().performClick()
        }
        fun write(text: String) {
            waitFor(hasSetTextAction(), "the editor")
            compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput(text)
        }

        click(TimelineR.string.compose_new)
        write(body)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        click(TimelineR.string.compose_save_draft)
        waitForNone(hasSetTextAction(), "the closed editor")
        click(TimelineR.string.compose_new)
        waitFor(hasText(body) and hasSetTextAction(), "the saved draft")
        click(TimelineR.string.compose_send)
        val posted = openThread and showing(body, substring = true)
        waitFor(posted, "the published post", 60_000)
        compose.onAllNodes(posted).onFirst().performClick()
        click(TimelineR.string.compose_reply)
        write(reply)
        click(TimelineR.string.compose_send)
        waitForNone(hasSetTextAction(), "the reply editor")
        waitFor(showing(reply, substring = true), "the reply in the thread", 60_000)
        waitForNone(hasText(string(TimelineR.string.compose_sending)), "the pending reply", 60_000)
        waitFor(showing(reply, substring = true), "the delivered reply")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waitFor(hasText(string(TimelineR.string.compose_new)), "Home after replying")
    }

    /** The user leaves the editor's activity while WorkManager is delivering a post with two attachments. */
    private fun publishMedia(account: SignedInAccount, marker: String) {
        val text = "Media post $marker"
        val posts = EntryPointAccessors.fromApplication(context, DebugSignIn.Accounts::class.java).posts()
        val files = InstrumentationRegistry.getInstrumentation().context.assets
        runBlocking {
            val attachments = listOf("sky.png" to "image/png", "pattern.mp4" to "video/mp4").map { (file, type) ->
                posts.importMedia(account.context, type, files.open(file)).copy(description = file)
            }
            posts.save(
                account.context,
                null,
                PostDraft(text = text, visibility = PostVisibility.UNLISTED, media = attachments),
            )
        }
        compose.onNode(hasText(string(TimelineR.string.compose_new)) and hasClickAction()).performClick()
        waitFor(hasText(text) and hasSetTextAction(), "the draft with attachments")
        compose.onNode(hasText(string(TimelineR.string.compose_send)) and hasClickAction()).performClick()
        waitForNone(hasSetTextAction(), "the media editor")
        val scenario = compose.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        try {
            val queue = runBlocking {
                withTimeout(120_000) {
                    posts.observe(account.context).first { rows -> rows.none { it.failure == null } }
                }
            }
            assertTrue("Media post failed: ${queue.firstOrNull()?.reason}", queue.isEmpty())
        } finally {
            scenario.moveToState(Lifecycle.State.RESUMED)
        }
        waitFor(openThread and showing(text, substring = true), "the media post after returning")
    }

    /** The sender keeps its task. The selected posting account does not become the reader. */
    private fun sharePhotoAndLink(
        my: HeadlessMy,
        token: String,
        author: SignedInAccount,
        reader: SignedInAccount,
        marker: String,
    ) {
        val resolver = context.contentResolver
        val label = "Shared photo $marker"
        val text = "$label https://example.org/photo/$marker"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$marker.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val photo = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        val choose = string(R.string.share_choose_account)
        val send = string(TimelineR.string.compose_send)
        val attachment = string(TimelineR.string.attachment_photo, 1)
        try {
            checkNotNull(resolver.openOutputStream(photo)).use { output ->
                InstrumentationRegistry.getInstrumentation().context.assets.open("sky.png").use { it.copyTo(output) }
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(photo, values, null, null)
            compose.activityRule.scenario.onActivity { activity ->
                activity.startActivity(
                    Intent(activity, ShareActivity::class.java).apply {
                        action = Intent.ACTION_SEND
                        type = "image/png"
                        putExtra(Intent.EXTRA_TEXT, text)
                        putExtra(Intent.EXTRA_STREAM, photo)
                        clipData = ClipData.newUri(resolver, "Photo", photo)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                )
            }
            waitFor(hasText(choose), "the share account chooser")
            val account = showing(author.handle) and hasClickAction()
            waitFor(account, "the posting account")
            compose.onAllNodes(account).onFirst().performClick()
            waitFor(hasText(text) and hasSetTextAction(), "the shared link")
            waitFor(hasContentDescription(attachment), "the copied PNG")
        } finally {
            // The original no longer exists when the person confirms the post.
            resolver.delete(photo, null, null)
        }
        compose.onNode(hasText(send) and hasClickAction()).performClick()
        waitForNone(hasSetTextAction(), "the closed share screen")
        waitFor(signedInAs(reader), "the unchanged reader after sharing")
        assertTrue(
            "the selected account did not publish the photo and link",
            eventually(90_000) {
                my.hasPhoto(token, author.id, marker)
            },
        )
    }

    @Test
    fun twoAccountsOnTwoServersAreAddedSwitchedAndSignedOutAndAnEndedSignInAsksToSignInAgain() {
        // The system's dialog of the local network permission is not part of the app's flow: the person grants it.
        if (Build.VERSION.SDK_INT >= 37) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                compose.activity.packageName,
                Manifest.permission.ACCESS_LOCAL_NETWORK,
            )
        }
        val my = HeadlessMy(myLocalUrl)
        val laylaTokens = my.signIn("layla")
        val renTokens = my.signIn("ren")

        // Two accounts on two servers are added; the added one is shown.
        val marker = UUID.randomUUID().toString().take(8)
        val initial = "Already on Home $marker"
        val arrived = "Arrived on Home $marker"
        val edited = "Revised on Home $marker"
        val token = laylaTokens.accessToken
        val first = my.changePost(token, text = initial)
        val layla = signIn(myLocalUrl, laylaTokens)
        waitFor(signedInAs(layla), "Home of ${layla.handle} once signed in")
        waitFor(showing(initial, substring = true), "the initial Home page")
        val id = my.changePost(token, text = arrived)
        waitFor(showing(arrived, substring = true), "the new post on Home without refreshing")
        my.changePost(token, id, edited)
        waitFor(showing(edited, substring = true), "the edit on Home")
        waitForNone(showing(arrived, substring = true), "the original text")
        my.changePost(token, id)
        waitForNone(showing(edited, substring = true), "the deleted post", 30_000)
        waitFor(showing(initial, substring = true), "the previous post after deletion")
        my.changePost(token, first)
        publishAndReply(marker)
        publishMedia(layla, marker)
        receiveMention(layla, my, renTokens.accessToken, marker)

        val ren = signIn(myUrl, renTokens)
        waitFor(signedInAs(ren), "Home of ${ren.handle} once signed in")
        assertEquals(setOf(layla, ren), runBlocking { accounts.accounts.first() }.toSet())

        sharePhotoAndLink(my, token, layla, ren, marker)

        // Each account keeps its own back stacks: a thread opened as ren is not in layla's Local, and is still in
        // ren's when the person switches back.
        open(R.string.destination_local)
        waitFor(openThread, "the posts of ren's Local timeline")
        compose.onAllNodes(openThread).onFirst().performClick()
        waitFor(threadTitle, "the thread opened as ren")
        switchTo(layla)
        open(R.string.destination_local)
        waitFor(openThread, "the posts of layla's Local timeline")
        assertTrue("layla's Local shows the thread opened as ren:\n${screen()}", !shows(threadTitle))

        // layla's sign-in ends on the server: the next request finds it, and Home asks to sign in again.
        my.revoke(laylaTokens.accessToken)
        my.revoke(laylaTokens.refreshToken)
        open(R.string.destination_federated)
        open(R.string.destination_home)
        waitFor(
            showing(string(TimelineR.string.home_needs_sign_in_message, layla.handle)),
            "Home's notice that the sign-in to ${layla.handle} ended",
        )
        waitFor(
            hasText(string(TimelineR.string.home_sign_in_again)) and hasClickAction(),
            "the way to sign in to ${layla.handle} again",
        )
        val needsSignIn = runBlocking { accounts.accounts.first() }.associate { it.context to it.needsSignIn }
        assertEquals(mapOf(layla.context to true, ren.context to false), needsSignIn)
        openSwitcher()
        waitFor(
            showing(string(SettingsR.string.settings_account_needs_sign_in, layla.handle), substring = true),
            "${layla.handle} in the account switcher, needing sign-in",
        )

        switchTo(ren, alreadyOpen = true)
        open(R.string.destination_local)
        waitFor(threadTitle, "the thread ren opened, after switching to layla and back")

        // Signing out of ren, with its confirmation.
        openSwitcher()
        val options = showing(string(SettingsR.string.settings_account_options, ren.handle))
        waitFor(options, "the options of ${ren.handle} in the account switcher")
        compose.onNode(options).performClick()
        val signOut = hasText(string(SettingsR.string.settings_sign_out)) and hasClickAction()
        waitFor(signOut, "Sign out in the options of ${ren.handle}")
        compose.onAllNodes(signOut).onFirst().performClick()
        waitFor(
            showing(string(SettingsR.string.settings_sign_out_title, ren.handle)),
            "the confirmation of the sign-out",
        )
        compose.onAllNodes(signOut).onFirst().performClick()
        waitForNone(hasText(ren.handle, substring = true), "${ren.handle} in the account switcher after the sign-out")

        // Nothing of ren is left: not the account, its tokens on the device or on my, nor anything naming it.
        assertEquals(listOf(layla.context), runBlocking { accounts.accounts.first() }.map { it.context })
        // The device is online: the sign-out revokes ren's tokens on my and leaves nothing of ren in the vault. Layla,
        // who must sign in again, has no tokens left there either.
        val vault = KeystoreTokenVault(context)
        val revoked = eventually(15_000) { my.verifyCredentials(renTokens.accessToken) == 401 }
        val names = runBlocking { vault.names() }
        assertTrue(
            "my still takes ren's access token 15 s after the sign-out " +
                "(verify_credentials ${my.verifyCredentials(renTokens.accessToken)}); the vault holds $names",
            revoked,
        )
        assertEquals("the vault after the sign-out", emptyList<String>(), names.filter { ren.context.key in it })
        assertEquals(
            "files of the app that still hold ren's tokens or ren's context",
            emptyList<String>(),
            filesHolding(listOf(renTokens.accessToken, renTokens.refreshToken, ren.context.key)),
        )
        open(R.string.destination_home)
        waitFor(
            showing(string(TimelineR.string.home_needs_sign_in_message, layla.handle)),
            "Home of ${layla.handle}, the account left, after signing out of ren",
        )
    }
}
