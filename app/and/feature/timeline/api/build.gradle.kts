// The destination keys of the timeline feature, and nothing else (ADR-0010 §6).
plugins {
    alias(libs.plugins.mycroblog.feature.api)
}

// A thread's and a medium's keys name the context they are read in.
dependencies {
    api(project(":core:model"))
}
