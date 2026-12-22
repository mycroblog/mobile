// The screens of the profile feature (ADR-0010 §6).
plugins {
    alias(libs.plugins.mycroblog.feature.impl)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.coil.compose)
    implementation(project(":core:social"))
    implementation(project(":feature:settings:api"))
    implementation(project(":feature:timeline:api"))
    implementation(project(":feature:events:api"))
    implementation(project(":feature:voice:api"))
    implementation(project(":feature:search:api"))

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    // The empty activity in which a unit test composes.
    debugImplementation(platform(libs.androidx.compose.bom))
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

android.testOptions.unitTests.isIncludeAndroidResources = true
