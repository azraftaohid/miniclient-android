package me.azraftaohid.miniclient.core

/** The largest files that the app handles without asking, or at all, in bytes (`A-5`). A file of exactly this size is still accepted. */
object Limits {
    private const val MIB = 1024L * 1024L

    const val VIEW_TEXT = 4 * MIB
    const val EDIT_TEXT = 1 * MIB
    const val RENDER_MARKDOWN = 1 * MIB
    const val LOAD_IMAGE = 50 * MIB

    /** Larger PDFs are previewed only after asking. */
    const val PDF_WITHOUT_ASKING = 100 * MIB

    /** Larger uploads go on after a restart only if the user wants that (`A-11`). */
    const val UPLOAD_WITHOUT_ASKING = 25 * MIB
}
