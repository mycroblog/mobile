// The screens of the notifications feature (ADR-0010 §6).
plugins {
    alias(libs.plugins.mycroblog.feature.impl)
}

dependencies {
    implementation(project(":feature:events:api"))
    implementation(project(":feature:voice:api"))
    implementation(project(":feature:settings:api"))
    implementation(project(":core:social"))
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.activity.compose)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    // The empty activity in which a unit test composes.
    debugImplementation(platform(libs.androidx.compose.bom))
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    implementation(project(":core:model"))
    implementation(project(":feature:timeline:api"))
    implementation(project(":feature:profile:api"))
    implementation(libs.androidx.compose.material3.adaptive)
    implementation(libs.androidx.compose.material3.adaptive.navigation3)
}

android.testOptions.unitTests.isIncludeAndroidResources = true
