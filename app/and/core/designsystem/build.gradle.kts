// The design system: the Material 3 theme and the components every screen shares (ADR-0002 §6), such as the one
// rendering of a post (#41).
plugins {
    alias(libs.plugins.mycroblog.android.library)
    alias(libs.plugins.mycroblog.android.compose)
}

dependencies {
    api(project(":core:model"))
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.coil.compose)
    // What a row opened is saved with its screen.
    api(libs.kotlinx.serialization.json)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.emoji2)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    // The empty activity in which a unit test composes.
    debugImplementation(platform(libs.androidx.compose.bom))
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

// The unit tests look for every emoji that the picker offers in the font.
val emoji: Directory = layout.settingsDirectory.dir("../../shared/emoji")

android.testOptions.unitTests.isIncludeAndroidResources = true
android.testOptions.unitTests.all { test ->
    test.inputs.dir(emoji).withPropertyName("emoji").withPathSensitivity(PathSensitivity.RELATIVE)
    test.systemProperty("mycroblog.emoji", emoji.asFile.absolutePath)
}
