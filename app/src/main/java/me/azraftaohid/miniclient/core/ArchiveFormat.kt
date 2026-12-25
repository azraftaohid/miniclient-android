package me.azraftaohid.miniclient.core

/** How miniserve can pack a folder. */
enum class ArchiveFormat(val queryValue: String, val extension: String) {
    ZIP("zip", "zip"),
    TAR_GZ("tar_gz", "tar.gz"),
    TAR("tar", "tar"),
}
