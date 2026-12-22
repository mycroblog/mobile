package dev.mycroblog.core.designsystem

import android.content.ActivityNotFoundException
import androidx.activity.result.ActivityResultLauncher

/** Opens the system's picker of documents of [types], where the system has one. */
fun ActivityResultLauncher<Array<String>>.pick(types: Array<String>) {
    try {
        launch(types)
    } catch (_: ActivityNotFoundException) {
        // A system without a picker has no documents to choose from.
    }
}
