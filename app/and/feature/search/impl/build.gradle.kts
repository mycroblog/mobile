// The screens of the search feature (ADR-0010 §6).
plugins {
    alias(libs.plugins.mycroblog.feature.impl)
}

dependencies {
    implementation(project(":feature:profile:api"))
    implementation(project(":core:social"))
    implementation(project(":feature:timeline:api"))
}
