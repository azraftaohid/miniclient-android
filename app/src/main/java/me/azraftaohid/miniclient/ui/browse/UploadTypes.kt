package me.azraftaohid.miniclient.ui.browse

import java.util.Locale

/** What the photo picker shows. */
internal enum class MediaChoice { IMAGES, VIDEOS, BOTH }

/**
 * What the user can choose for an upload.
 *
 * @property documents MIME types for the file picker
 * @property media null if the server accepts neither images nor videos
 */
internal data class UploadTypes(val documents: List<String>, val media: MediaChoice?) {
    companion object {
        private const val ANYTHING = "*/*"

        /**
         * Reads what the server was started with (`-m`, `-M`). It only filters what is offered. miniserve itself accepts
         * every file.
         *
         * @param accepted MIME types, and extensions such as `.md`. Empty if there is no limit.
         * @param typeOf the MIME type that Android gives to files with an extension. Do not use the app's own list: the
         *   file picker would then hide files whose type Android does not know, such as `.kt` on Android 10.
         */
        fun of(accepted: List<String>, typeOf: (extension: String) -> String?): UploadTypes {
            if (accepted.isEmpty()) return UploadTypes(listOf(ANYTHING), MediaChoice.BOTH)
            val types = accepted.map { entry ->
                val lower = entry.lowercase(Locale.ROOT)
                if ('/' in lower) lower else typeOf(lower.removePrefix("."))
            }
            val known = types.filterNotNull().distinct()
            val hasImages = known.any { it == ANYTHING || it.startsWith("image/") }
            val hasVideos = known.any { it == ANYTHING || it.startsWith("video/") }
            return UploadTypes(
                documents = if (null in types || ANYTHING in known) listOf(ANYTHING) else known,
                media = when {
                    hasImages && hasVideos -> MediaChoice.BOTH
                    hasImages -> MediaChoice.IMAGES
                    hasVideos -> MediaChoice.VIDEOS
                    else -> null
                },
            )
        }
    }
}
