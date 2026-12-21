plugins {
    alias(libs.plugins.mycroblog.feature.impl)
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:social"))
    implementation(libs.androidx.activity.compose)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
