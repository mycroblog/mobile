// The screens of the timeline feature (ADR-0010 §6): the timelines, a post's thread, and the viewer of its media.
plugins {
    alias(libs.plugins.mycroblog.feature.impl)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    implementation(project(":feature:events:api"))
    implementation(project(":feature:voice:api"))
    implementation(project(":core:social"))
    implementation(project(":feature:profile:api"))
    implementation(project(":feature:search:api"))
    implementation(project(":core:model"))
    implementation(libs.androidx.activity.compose)
    // Home opens the server screen of the settings feature, by its key.
    implementation(project(":feature:settings:api"))
    // A timeline and a thread are a list and a detail at an expanded width (ADR-0010 §4).
    implementation(libs.androidx.compose.material3.adaptive)
    implementation(libs.androidx.compose.material3.adaptive.navigation3)
    // The media viewer: its images, and its video, audio and animations on Media3.
    implementation(libs.coil.compose)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material.icons.extended)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    // The empty activity in which a unit test composes.
    debugImplementation(platform(libs.androidx.compose.bom))
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

android.testOptions.unitTests.isIncludeAndroidResources = true
