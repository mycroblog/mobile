// The screens of the settings feature (ADR-0010 §6).
plugins {
    alias(libs.plugins.mycroblog.feature.impl)
}

// The ViewModel's tests answer with the shared fixtures (ADR-0002 §2) of shared/fixtures of the repository, never a
// copy. The directory is an input of the test task, so that a changed fixture runs the tests again.
val fixtures: Directory = layout.settingsDirectory.dir("../../shared/fixtures")

android {
    // The tests of a screen read its strings.
    testOptions.unitTests.isIncludeAndroidResources = true
    testOptions.unitTests.all { test ->
        test.inputs.dir(fixtures).withPropertyName("fixtures").withPathSensitivity(PathSensitivity.RELATIVE)
        test.systemProperty("mycroblog.fixtures", fixtures.asFile.absolutePath)
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:social"))
    implementation(project(":feature:profile:api"))
    implementation(libs.coil.compose)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)
    implementation(libs.androidx.compose.material.icons.extended)
    // The server screen asks for a permission at run time (LocalNetworkPermission.kt).
    implementation(libs.androidx.activity.compose)
    // The server screen lays out its form by the window's height class (ADR-0010 §4).
    implementation(libs.androidx.compose.material3.adaptive)
    // The icons of the accounts in the settings.
    implementation(libs.androidx.compose.material.icons.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // The ViewModel's tests give its repository an engine that answers as each case needs.
    testImplementation(project(":core:data"))
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.kotlinx.serialization.json)
    // The tests of a screen compose it on the JVM.
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
}
