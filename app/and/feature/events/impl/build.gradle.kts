plugins {
    alias(libs.plugins.mycroblog.feature.impl)
}

dependencies {
    implementation(project(":core:social"))
    implementation(project(":feature:profile:api"))
    implementation(project(":feature:timeline:api"))
    implementation(project(":feature:voice:api"))
    implementation(libs.androidx.activity.compose)
    testImplementation(libs.junit)
}
