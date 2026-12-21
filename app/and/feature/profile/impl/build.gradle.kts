// The screens of the profile feature (ADR-0010 §6).
plugins {
    alias(libs.plugins.mycroblog.feature.impl)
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
}
