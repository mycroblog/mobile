// The screens of the notifications feature (ADR-0010 §6).
plugins {
    alias(libs.plugins.mycroblog.feature.impl)
}

dependencies {
    implementation(project(":feature:events:api"))
    implementation(project(":feature:voice:api"))
    implementation(project(":feature:settings:api"))
    implementation(project(":core:social"))
    testImplementation(libs.junit)
    implementation(project(":core:model"))
    implementation(project(":feature:timeline:api"))
    implementation(project(":feature:profile:api"))
    implementation(libs.androidx.compose.material3.adaptive)
    implementation(libs.androidx.compose.material3.adaptive.navigation3)
    implementation(libs.coil.compose)
}
