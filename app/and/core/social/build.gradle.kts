// Shared social lists and actions depend only on screen interfaces, never the database or network implementation.
plugins {
    alias(libs.plugins.mycroblog.android.library)
    alias(libs.plugins.mycroblog.android.compose)
    alias(libs.plugins.mycroblog.hilt)
}

dependencies {
    implementation(project(":core:designsystem"))
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.coil.compose)
    implementation(libs.androidx.emoji2.emojipicker)
    implementation(libs.androidx.compose.material.icons.extended)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
