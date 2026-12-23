package dev.mycroblog.feature.settings.impl

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.ReadingList

/** The pages of the project about the apps, in the language of the browser, and where to write to. */
private const val TERMS = "https://mobile.mycroblog.dev/terms"
private const val PRIVACY = "https://mobile.mycroblog.dev/privacy"
private const val CHILD_SAFETY = "https://mobile.mycroblog.dev/child-safety"
private const val CONTACT = "hello@mycroblog.dev"

/** What the app is and what it promises, for everyone who opens its settings. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AboutAppScreen(onUp: (() -> Unit)?) {
    val context = LocalContext.current
    val version = remember(context) { versionOf(context) }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.app_about)) },
            navigationIcon = { if (onUp != null) NavigateUpButton(onClick = onUp) },
        )
    }) { padding ->
        ReadingList(contentPadding = padding) {
            item {
                ListItem(supportingContent = { Text(version) }) { Text(stringResource(R.string.app_about_version)) }
            }
            item { BrowserRow(TERMS, stringResource(R.string.app_about_terms)) }
            item { BrowserRow(PRIVACY, stringResource(R.string.about_privacy)) }
            item { BrowserRow(CHILD_SAFETY, stringResource(R.string.app_about_child_safety)) }
            item {
                ListItem(
                    // The address is all that a device without an app for mail can use.
                    supportingContent = { Text(CONTACT) },
                    modifier = Modifier.clickable { writeMail(context) },
                ) { Text(stringResource(R.string.app_about_feedback)) }
            }
        }
    }
}

/** Asks to agree to the terms before a sign-in. Reading without an account does not come here. */
@Composable
fun TermsDialog(onAgree: () -> Unit, onDismiss: () -> Unit) {
    val browser = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.terms_title)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.terms_message))
                TextButton(onClick = { browser.openUri(TERMS) }) { Text(stringResource(R.string.app_about_terms)) }
                TextButton(onClick = { browser.openUri(PRIVACY) }) { Text(stringResource(R.string.about_privacy)) }
                Text(stringResource(R.string.terms_consent))
            }
        },
        confirmButton = {
            TextButton(onClick = onAgree, modifier = Modifier.testTag("agree-to-terms")) {
                Text(stringResource(R.string.terms_agree))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

/** The version of the store and the number of the build, as "1.0 (12)". */
private fun versionOf(context: Context): String {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    return "${info.versionName} (${info.longVersionCode})"
}

private fun writeMail(context: Context) {
    try {
        context.startActivity(Intent(Intent.ACTION_SENDTO, "mailto:$CONTACT".toUri()))
    } catch (_: ActivityNotFoundException) {
        // No app for mail: the row shows the address.
    }
}
