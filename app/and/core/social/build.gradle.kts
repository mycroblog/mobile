// Shared social lists and actions depend only on screen interfaces, never the database or network implementation.
plugins {
    alias(libs.plugins.mycroblog.android.library)
    alias(libs.plugins.mycroblog.android.compose)
    alias(libs.plugins.mycroblog.hilt)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    implementation(project(":core:designsystem"))
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.coil.compose)
    implementation(libs.androidx.compose.material.icons.extended)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    // The empty activity in which a unit test composes.
    debugImplementation(platform(libs.androidx.compose.bom))
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

/** The emoji that both apps offer and their license, in the assets as `shared/emoji` has them. */
abstract class EmojiAssets
    @Inject
    constructor(private val files: FileSystemOperations) : DefaultTask() {
        @get:InputFiles
        @get:PathSensitive(PathSensitivity.NAME_ONLY)
        abstract val emoji: ConfigurableFileCollection

        @get:OutputDirectory
        abstract val assets: DirectoryProperty

        @TaskAction
        fun copy() {
            files.sync {
                from(emoji)
                into(assets.dir("emoji"))
            }
        }
    }

val emojiAssets = tasks.register<EmojiAssets>("emojiAssets") {
    val shared = layout.settingsDirectory.dir("../../shared/emoji")
    emoji.from(shared.file("emoji.json"), shared.file("LICENSE"))
}

androidComponents.onVariants { it.sources.assets?.addGeneratedSourceDirectory(emojiAssets, EmojiAssets::assets) }

android.testOptions.unitTests.isIncludeAndroidResources = true
