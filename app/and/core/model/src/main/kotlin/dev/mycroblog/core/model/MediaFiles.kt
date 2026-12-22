package dev.mycroblog.core.model

import java.io.File

/** A copy of a medium on this device, with the type its server named. */
data class MediaCopy(val file: File, val mimeType: String)

/** Copies the files of media to this device, for another app. */
interface MediaFiles {
    /** A temporary copy of the file at [url], a public address that needs no sign-in. */
    suspend fun copy(url: String): MediaCopy

    /** Puts the file at [url] into the reader's own pictures, videos or music. */
    suspend fun save(url: String)
}
