// The screens of the bookmarks feature (ADR-0010 §6).
plugins {
    alias(libs.plugins.mycroblog.feature.impl)
}

dependencies {
    implementation(project(":core:social"))
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(project(":feature:timeline:api"))
}
