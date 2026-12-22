package dev.mycroblog.feature.settings.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.MotionImage
import dev.mycroblog.core.designsystem.SectionHeader
import dev.mycroblog.core.designsystem.readerDate
import dev.mycroblog.core.model.ServerProfile

internal fun LazyListScope.serverProfile(server: ServerProfile) {
    item {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            server.image?.let {
                MotionImage(it, server.imageAlt, Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large))
            }
            Text(server.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
            Text(server.domain, color = MaterialTheme.colorScheme.onSurfaceVariant)
            server.introduction?.let { SelectionContainer { Text(it) } }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                server.members?.let {
                    Text(
                        pluralStringResource(R.plurals.about_members, it, it),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                server.startedAt?.let {
                    Text(
                        stringResource(R.string.about_since, readerDay(it)),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
    server.closure?.let { closure ->
        item {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.errorContainer,
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.about_closure), style = MaterialTheme.typography.titleMedium)
                    closure.message?.let { Text(it) }
                    Text(stringResource(R.string.about_closes, readerDate(closure.closesAt.toEpochMilliseconds())))
                    Text(stringResource(R.string.about_export, readerDate(closure.exportUntil.toEpochMilliseconds())))
                }
            }
        }
    }
    if (server.rules.isNotEmpty()) {
        item { SectionHeader(stringResource(R.string.about_rules)) }
        itemsIndexed(server.rules) { index, rule ->
            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text((index + 1).toString(), color = MaterialTheme.colorScheme.primary)
                Column(Modifier.padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(rule.text, style = MaterialTheme.typography.titleMedium)
                    rule.hint?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
    }
    if (server.contact != null || server.email != null) {
        item {
            SectionHeader(stringResource(R.string.about_contact))
            SelectionContainer {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    server.contact?.let { Text("@" + it) }
                    server.email?.let { Text(it) }
                }
            }
        }
    }
    if (server.terms != null || server.privacy != null || server.commerce != null) {
        item {
            SectionHeader(stringResource(R.string.about_policies))
            Column {
                server.terms?.let { BrowserRow(it, stringResource(R.string.about_terms)) }
                server.privacy?.let { BrowserRow(it, stringResource(R.string.about_privacy)) }
                server.commerce?.let { BrowserRow(it, stringResource(R.string.about_commerce)) }
            }
        }
    }
    item {
        Column(Modifier.padding(vertical = 16.dp)) {
            server.status?.let { BrowserRow(it, stringResource(R.string.about_status)) }
            server.source?.let { BrowserRow(it, stringResource(R.string.about_source)) }
            Text(
                stringResource(R.string.about_version, server.version),
                Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
