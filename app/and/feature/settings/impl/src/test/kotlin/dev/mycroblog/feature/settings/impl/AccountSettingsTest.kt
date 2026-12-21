package dev.mycroblog.feature.settings.impl

import dev.mycroblog.core.model.AccountButton
import dev.mycroblog.core.model.AccountItem
import dev.mycroblog.core.model.AccountSection
import dev.mycroblog.core.model.SignedInAccount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountSettingsTest {
    @Test
    fun serverPreferencesArePartitionedByPurpose() {
        listOf("locale", "zone").forEach { assertEquals(PreferenceGroup.LANGUAGE, PreferenceGroup.of(it)) }
        listOf("insert", "cards", "languages").forEach { assertEquals(PreferenceGroup.READING, PreferenceGroup.of(it)) }
        listOf("alt", "visibility", "reply", "announce", "quote", "language").forEach {
            assertEquals(PreferenceGroup.WRITING, PreferenceGroup.of(it))
        }
    }

    @Test
    fun accountToolsNeverChooseAnotherAccountOnExpiryOrGuestSwitch() {
        val a = SignedInAccount("https://a.example", "1", "sam", "Sam")
        val b = a.copy(origin = "https://b.example")
        val ui = SettingsUiState(listOf(a, b), b.context.key)
        assertEquals(b, ui.selected)
        assertNull(ui.copy(shownKey = null).selected)
        assertNull(ui.copy(accounts = listOf(a, b.copy(needsSignIn = true))).selected)
        assertNull(ui.copy(accounts = listOf(a)).selected)
    }

    @Test
    fun serverProvidedNamesNeverBecomeTranslationKeys() {
        val plan = AccountItem("Default visibility", "On", "visibility")
        assertNull(plan.labelId(AccountSection.PLANS))
        assertNull(plan.labelId(AccountSection.SUPPORTERS))
        assertNull(plan.labelId(AccountSection.ABOUT))
        assertEquals(R.string.pref_visibility, plan.labelId(AccountSection.PUBLISHING))
        assertEquals(R.string.pref_locale, plan.copy(target = "locale").labelId(AccountSection.PUBLISHING))
    }

    @Test
    fun fixedRulesAndDestructiveButtonsAreNotSwitches() {
        val row = AccountItem("Mentions", "On", "mention/email")
        assertNull(row.checked)
        assertNull(row.copy(buttons = listOf(AccountButton.DELETE)).toggle)
        assertEquals(true, row.copy(buttons = listOf(AccountButton.DISABLE)).checked)
        assertEquals(false, row.copy(buttons = listOf(AccountButton.ENABLE)).checked)
        val emoji = row.copy(buttons = listOf(AccountButton.DISPLAY, AccountButton.DELETE))
        assertEquals(AccountButton.DISPLAY, emoji.toggle)
        assertEquals(false, emoji.checked)
    }
}
