package com.example.data.model

import kotlinx.serialization.Serializable

enum class SortMethod(val queryValue: String, val label: String) {
    NAME("name", "Name"),
    SIZE("size", "Size"),
    DATE("date", "Modified")
}

enum class SortOrder(val queryValue: String, val label: String) {
    ASC("asc", "Ascending"),
    DESC("desc", "Descending")
}

enum class ArchiveType(val queryValue: String, val extension: String, val label: String) {
    ZIP("zip", "zip", "ZIP Archive (.zip)"),
    TAR_GZ("tar_gz", "tar.gz", "Gzipped Tar (.tar.gz)"),
    TAR("tar", "tar", "Tarball (.tar)")
}

enum class ViewerKind {
    MARKDOWN,
    CODE,
    IMAGE,
    PDF,
    MEDIA,
    BINARY
}

data class BreadcrumbItem(
    val name: String,
    val href: String?, // null when current directory
    val relativePath: String
)

data class MiniserveCapabilities(
    val uploadEnabled: Boolean = false,
    val mkdirEnabled: Boolean = false,
    val pastebinEnabled: Boolean = false,
    val rmEnabled: Boolean = false,
    val tarEnabled: Boolean = false,
    val tarGzEnabled: Boolean = false,
    val zipEnabled: Boolean = false,
    val dirSizeApiRoute: String? = null,
    val uploadAction: String? = null,
    val mkdirAction: String? = null,
    val uploadAcceptMime: String? = null
) {
    val hasAnyArchive: Boolean
        get() = tarEnabled || tarGzEnabled || zipEnabled
}

data class MiniserveEntry(
    val name: String,
    val isDirectory: Boolean,
    val isSymlink: Boolean = false,
    val symlinkTarget: String? = null,
    val href: String,
    val relativePath: String,
    val sizeDisplay: String? = null,
    val modifiedDate: String? = null,
    val modifiedRelative: String? = null,
    val canDelete: Boolean = false,
    val rmAction: String? = null
) {
    val displayName: String
        get() = name.trimEnd('/')
}

data class DirectoryListing(
    val currentUrl: String,
    val relativePath: String,
    val pageTitle: String,
    val breadcrumbs: List<BreadcrumbItem>,
    val entries: List<MiniserveEntry>,
    val capabilities: MiniserveCapabilities,
    val readmeFilename: String? = null,
    val readmeHtml: String? = null,
    val isRoot: Boolean = true,
    val singleFileDetected: Boolean = false,
    val singleFileContentType: String? = null
)

@Serializable
data class EndpointConnection(
    val id: Long = 0,
    val name: String,
    val baseUrl: String,
    val username: String = "",
    val password: String = "",
    val allowInsecureTls: Boolean = false
)

enum class TransferDirection {
    UPLOAD,
    DOWNLOAD
}

enum class TransferStatus {
    QUEUED,
    ACTIVE,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class TransferItem(
    val id: String,
    val fileName: String,
    val direction: TransferDirection,
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = -1L,
    val bytesPerSecond: Long = 0L,
    val status: TransferStatus = TransferStatus.QUEUED,
    val remotePath: String = "",
    val savedUriString: String? = null,
    val savedDisplayPath: String? = null,
    val mimeType: String? = null,
    val sha256Hex: String? = null,
    val errorMessage: String? = null
) {
    val progressFraction: Float?
        get() = if (totalBytes > 0L) (bytesTransferred.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null
}
