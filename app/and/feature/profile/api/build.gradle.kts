// The destination keys of the profile feature, and nothing else (ADR-0010 §6).
plugins {
    alias(libs.plugins.mycroblog.feature.api)
}

dependencies {
    api(project(":core:model"))
}
