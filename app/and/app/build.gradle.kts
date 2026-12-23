// The app: one activity (ADR-0010 §1), the root navigation, and the features put together.
plugins {
    alias(libs.plugins.mycroblog.android.application)
    alias(libs.plugins.mycroblog.android.compose)
    alias(libs.plugins.mycroblog.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.mycroblog.app"
    // Keep every interface language available offline.
    bundle.language.enableSplit = false
    defaultConfig {
        applicationId = "dev.mycroblog.app"
        versionCode = providers.gradleProperty("betaVersionCode").orNull?.toInt() ?: 1
        versionName = "1.0.0"
        // The UI-flow tests (ADR-0006 §1), in src/androidTest, on an emulator (task android:test-flow).
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Each test starts from a fresh app, whatever an earlier test, run or drive session left on the device.
        testInstrumentationRunnerArguments["clearPackageData"] = "true"
    }
    buildTypes.getByName("release") {
        isMinifyEnabled = true
        isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
    // The emoji font is read from the package in place, and its pictures are compressed already.
    androidResources.noCompress += "ttf"
    sourceSets.getByName("androidTest").assets.srcDir("../../../shared/fixtures/posting")
    testOptions.execution = "ANDROIDX_TEST_ORCHESTRATOR"
}

dependencies {
    implementation(project(":core:data"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:social"))
    listOf(
        "timeline", "notifications", "search", "messages", "profile", "bookmarks",
        "events", "voice", "settings",
    ).forEach {
        implementation(project(":feature:$it:impl"))
    }

    implementation(libs.androidx.activity.compose)
    // Links of posts open in a Custom Tab (MainActivity).
    implementation(libs.androidx.browser)
    // The app's image loader: images over the shared OkHttp, and animated GIF and WebP (MycroblogApplication).
    implementation(libs.coil.compose)
    implementation(libs.coil.gif)
    implementation(libs.coil.network.okhttp)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.material3.adaptive)
    implementation(libs.androidx.compose.material3.adaptive.navigation.suite)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.androidx.hilt.work)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.work.runtime)
    implementation(libs.firebase.messaging)
    implementation(libs.kotlinx.serialization.core)
    ksp(libs.androidx.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    // The empty activity in which a unit test composes.
    debugImplementation(platform(libs.androidx.compose.bom))
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    testImplementation(libs.kotlinx.serialization.json)
    // The scenes of the store screenshots (StoreScenesTest): the real app over recorded answers.
    testImplementation(libs.hilt.android.testing)
    kspTest(libs.hilt.compiler)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.androidx.sqlite.bundled.jvm)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestUtil(libs.androidx.test.orchestrator)
    androidTestUtil(libs.androidx.test.services)
}

val storeFixtures = layout.settingsDirectory.dir("../../shared/fixtures/store")
val storeArt = layout.settingsDirectory.dir("../../tools/shots/art")
val storeContent = layout.settingsDirectory.dir("../../tools/shots/content")
val navigationFixtures = layout.settingsDirectory.dir("../../shared/fixtures/navigation")
android.testOptions.unitTests.isIncludeAndroidResources = true
android.testOptions.unitTests.all { test ->
    test.inputs.dir(navigationFixtures).withPropertyName("navigation").withPathSensitivity(PathSensitivity.RELATIVE)
    test.systemProperty("mycroblog.navigation", navigationFixtures.asFile.absolutePath)
    test.inputs.dir(storeFixtures).withPropertyName("store").withPathSensitivity(PathSensitivity.RELATIVE)
    test.systemProperty("mycroblog.store", storeFixtures.asFile.absolutePath)
    test.inputs.dir(storeArt).withPropertyName("art").withPathSensitivity(PathSensitivity.RELATIVE)
    test.systemProperty("mycroblog.art", storeArt.asFile.absolutePath)
    test.inputs.dir(storeContent).withPropertyName("content").withPathSensitivity(PathSensitivity.RELATIVE)
    test.systemProperty("mycroblog.content", storeContent.asFile.absolutePath)
    listOf("SHOTS", "SHOTS_DEVICE", "SHOTS_LANGUAGE").forEach {
        test.inputs.property(it, providers.environmentVariable(it).orElse(""))
    }
}
