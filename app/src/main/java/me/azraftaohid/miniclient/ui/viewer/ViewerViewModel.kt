package me.azraftaohid.miniclient.ui.viewer

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.azraftaohid.miniclient.core.FileTypes
import me.azraftaohid.miniclient.core.Limits
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.core.ViewerKind
import me.azraftaohid.miniclient.editing.DraftStore
import me.azraftaohid.miniclient.files.PreviewFolder
import me.azraftaohid.miniclient.files.RemoteFileInfo
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.transfers.TransferEngine
import me.azraftaohid.miniclient.transfers.TransferKind
import me.azraftaohid.miniclient.ui.editor.EditorLauncher
import me.azraftaohid.miniclient.ui.markdown.MarkdownSource

internal sealed interface ViewerContent

/**
 * @property tokens what to color, in order. Empty until they are found, and for long texts.
 * @property isEditable false if the text is not UTF-8 (`A-6`)
 * @property markdown null for anything but Markdown
 */
internal class TextContent(
    val rows: TextRows,
    val language: String,
    val isEditable: Boolean,
    val markdown: MarkdownContent? = null,
    val tokens: List<Token> = emptyList(),
) : ViewerContent

/** @property isTooLarge whether only the source can be shown (`A-5`, `VIEW-09`) */
internal class MarkdownContent(val source: MarkdownSource, val isTooLarge: Boolean)

internal class ImageContent(val image: Bitmap) : ViewerContent

internal class PdfContent(val pages: PdfPages) : ViewerContent

/**
 * Audio or video.
 *
 * @property player reads the file as needed, and is released when the content is replaced or the viewer closes
 */
internal class MediaContent(val player: Player, val mimeType: String) : ViewerContent

/**
 * A file that is not shown, because of its type or for another [reason].
 *
 * @property size in bytes, or null if unknown
 * @property offer what the user can still do, or null for nothing
 */
internal data class OtherContent(
    val mimeType: String,
    val size: Long?,
    val reason: String? = null,
    val offer: PreviewOffer? = null,
) : ViewerContent

internal enum class PreviewOffer {
    PREVIEW,

    /** The PDF is larger than [Limits.PDF_WITHOUT_ASKING]. */
    PREVIEW_LARGE_PDF,
}

/** @property total in bytes, or null if unknown */
internal data class PreviewProgress(val received: Long, val total: Long?)

/**
 * The find bar.
 *
 * @property matches where [query] is in the text, or null while it is being searched
 * @property current the index of the match that was jumped to
 * @property jumps changes whenever the view has to scroll to the current match
 */
internal class FindState(
    val query: String = "",
    val matches: IntArray? = IntArray(0),
    val current: Int = 0,
    val jumps: Int = 0,
)

/** How a Markdown file is shown. */
internal enum class MarkdownTab { RENDERED, SOURCE }

/** Where the file's link goes. */
internal enum class LinkTarget { SHARE, BROWSER }

/** The user has asked for the file's link. It is still being looked up if there is neither a [link] nor an [error]. */
internal data class LinkRequest(val target: LinkTarget, val link: String? = null, val error: ServerError? = null) {
    val isRunning: Boolean get() = link == null && error == null
}

internal data class ViewerFailure(val error: ServerError, val address: ServerAddress)

/**
 * @property name empty until it is known. The address of a server that shares one file does not tell.
 * @property isClosed whether the server was deleted
 * @property content null until the file has been read
 * @property progress how much of a PDF has arrived. Other files are small, or are not loaded.
 * @property wordWrap null until the setting has been read. Changing it here does not change the setting.
 * @property find null while the find bar is closed
 * @property tab matters only for Markdown
 * @property canEdit whether the text can be opened in the editor, as far as the app knows
 * @property isOutdated whether this app has changed the file since it was read (`EDIT-02`)
 * @property link null unless the user has just asked for the link
 */
internal data class ViewerState(
    val name: String,
    val isClosed: Boolean = false,
    val isLoading: Boolean = false,
    val content: ViewerContent? = null,
    val progress: PreviewProgress? = null,
    val failure: ViewerFailure? = null,
    val wordWrap: Boolean? = null,
    val lineNumbers: Boolean = true,
    val find: FindState? = null,
    val tab: MarkdownTab = MarkdownTab.RENDERED,
    val canEdit: Boolean = false,
    val isOutdated: Boolean = false,
    val link: LinkRequest? = null,
) {
    /** Whether the text itself is on the screen, and can be searched and wrapped. */
    val isTextShown: Boolean
        get() = content is TextContent && (content.markdown == null || tab == MarkdownTab.SOURCE)
}

/**
 * One open file. It is read once, when this is created, and not again after a rotation (`INV-23`).
 *
 * @param openPlayer prepares a player, which does not start by itself. Called on the main thread.
 * @param openPdf returns null if the PDF cannot be shown
 */
internal class ViewerViewModel(
    private val serverId: String,
    private val path: RemotePath,
    private val files: RemoteFiles,
    private val previews: PreviewFolder,
    private val servers: ServerStore,
    private val settings: SettingsStore,
    drafts: DraftStore,
    private val transfers: TransferEngine,
    private val openPlayer: suspend (serverId: String, RemotePath) -> Player,
    private val openPdf: (File) -> PdfPages? = PdfPages::openOrNull,
) : ViewModel() {
    val editor = EditorLauncher(drafts, viewModelScope)
    private val current = MutableStateFlow(ViewerState(name = path.name.orEmpty()))
    val state: StateFlow<ViewerState> = current.asStateFlow()

    private var loading: Job? = null
    private var searching: Job? = null
    private var linking: Job? = null
    private var isLargePdfAllowed = false

    init {
        load()
        viewModelScope.launch {
            files.changedFiles.collect { changed ->
                if (changed == RemoteRef(serverId, path)) current.update { it.copy(isOutdated = true) }
            }
        }
        viewModelScope.launch {
            settings.settings.collect { new ->
                current.update { it.copy(lineNumbers = new.lineNumbers, wordWrap = it.wordWrap ?: new.wordWrap) }
            }
        }
    }

    /** Reads the file. Call this again only if it is not shown, for example after a failure. */
    fun load() {
        loading?.cancel()
        current.update {
            it.copy(isLoading = true, content = null, progress = null, failure = null, canEdit = false, isOutdated = false)
        }
        loading = viewModelScope.launch {
            try {
                loadFile()
            } catch (e: ServerException) {
                val address = servers.find(serverId)?.address
                show {
                    it.copy(isClosed = address == null, failure = address?.let { known -> ViewerFailure(e.error, known) })
                }
            }
        }
    }

    /** Does what [OtherContent.offer] says. */
    fun acceptOffer() {
        val offer = (current.value.content as? OtherContent)?.offer ?: return
        if (offer == PreviewOffer.PREVIEW_LARGE_PDF) isLargePdfAllowed = true
        load()
    }

    /** Stops loading a PDF. What has arrived is deleted. */
    fun cancelPreview() {
        val progress = current.value.progress ?: return
        loading?.cancel()
        current.update {
            val content =
                OtherContent("application/pdf", progress.total, "The preview was cancelled.", PreviewOffer.PREVIEW)
            it.copy(isLoading = false, content = content, progress = null)
        }
    }

    /** Ends the loading, unless something has replaced it. */
    private suspend fun show(change: (ViewerState) -> ViewerState) {
        currentCoroutineContext().ensureActive()
        current.update { change(it).copy(isLoading = false, progress = null) }
    }

    private suspend fun showOther(info: RemoteFileInfo, reason: String? = null, offer: PreviewOffer? = null) =
        show { it.copy(content = OtherContent(FileTypes.mimeType(info.name, info.contentType), info.size, reason, offer)) }

    private suspend fun loadFile() {
        var info = RemoteFileInfo(path.name.orEmpty(), contentType = null, size = null)
        var kind = FileTypes.viewerKind(info.name)
        // Text and images are recognized by their names, so one request is enough for them.
        if (path.isRoot || kind !in setOf(ViewerKind.TEXT, ViewerKind.MARKDOWN, ViewerKind.IMAGE)) {
            info = files.fileInfo(serverId, path)
            kind = FileTypes.viewerKind(info.name, info.contentType)
            current.update { it.copy(name = info.name) }
        }
        try {
            when (kind) {
                ViewerKind.TEXT -> loadText(info, isMarkdown = false)
                ViewerKind.MARKDOWN -> loadText(info, isMarkdown = true)
                ViewerKind.IMAGE -> loadImage(info)
                ViewerKind.PDF -> loadPdf(info)
                ViewerKind.MEDIA -> loadMedia(info)
                ViewerKind.OTHER -> showOther(info)
            }
        } catch (e: ServerException) {
            // Reading the same file again would not help.
            if (e.error !is ServerError.TooLarge && e.error != ServerError.NotText) throw e
            showOther(info, e.error.message)
        }
    }

    private suspend fun loadText(info: RemoteFileInfo, isMarkdown: Boolean) {
        val file = files.readText(serverId, path)
        val language = FileTypes.language(info.name, info.contentType)
        val rows = withContext(Dispatchers.Default) { TextRows(file.text) }
        val markdown = if (isMarkdown) {
            MarkdownContent(MarkdownSource(files, serverId, path), isTooLarge = file.size > Limits.RENDER_MARKDOWN)
        } else {
            null
        }
        show {
            val tab = if (markdown?.isTooLarge == true) MarkdownTab.SOURCE else it.tab
            it.copy(content = TextContent(rows, language, file.isEditable, markdown), tab = tab, canEdit = canEdit())
        }
        // The text is readable before it has its colors.
        val tokens = withContext(Dispatchers.Default) { SyntaxHighlighter.tokens(file.text, language) }
        show { it.copy(content = TextContent(rows, language, file.isEditable, markdown, tokens)) }
    }

    /** Opening a file does not ask the server about its folder, so [edit] does if nobody knows yet. */
    private fun canEdit(): Boolean =
        path.parent?.let { files.knownUploadPermission(RemoteRef(serverId, it)) != false } == true

    fun edit() {
        val folder = path.parent ?: return
        editor.edit(RemoteRef(serverId, path)) {
            if (!files.canUploadTo(RemoteRef(serverId, folder))) {
                current.update { it.copy(canEdit = false) }
                throw ServerException(ServerError.UploadsNotAllowed)
            }
        }
    }

    private suspend fun loadImage(info: RemoteFileInfo) {
        val bytes = files.readImage(serverId, path)
        val image = withContext(Dispatchers.Default) { decodeImageOrNull(bytes) }
        if (image == null) showOther(info, "This image is damaged, or this phone cannot show its format.")
        else show { it.copy(content = ImageContent(image)) }
    }

    /** Shows the PDF until this ViewModel is closed, and then deletes it from the phone (`SEC-04`). */
    private suspend fun loadPdf(info: RemoteFileInfo) {
        val limit = if (isLargePdfAllowed) Long.MAX_VALUE else Limits.PDF_WITHOUT_ASKING
        if (info.size != null && info.size > limit) return askAboutLargePdf(info)
        current.update { it.copy(progress = PreviewProgress(0, info.size)) }
        // Cleaning up must not have to wait for the main thread.
        withContext(Dispatchers.IO) {
            val file = previews.create(serverId, "pdf")
            var pages: PdfPages? = null
            try {
                files.copyTo(file, serverId, path, limit) { received ->
                    if (isActive) current.update { it.copy(progress = PreviewProgress(received, info.size)) }
                }
                pages = openPdf(file)
                if (pages != null) {
                    show { it.copy(content = PdfContent(pages)) }
                    awaitCancellation()
                }
            } catch (e: ServerException) {
                if (e.error !is ServerError.TooLarge) throw e
                // The server did not say how large it is.
                return@withContext askAboutLargePdf(info)
            } finally {
                withContext(NonCancellable) { pages?.close() }
                previews.delete(file)
            }
            showOther(info, "This PDF is damaged or protected with a password.")
        }
    }

    private suspend fun askAboutLargePdf(info: RemoteFileInfo) = showOther(
        info,
        "This PDF is larger than ${FileTypes.formatBytes(Limits.PDF_WITHOUT_ASKING)}. Loading it can take long and " +
            "needs as much free space on this phone.",
        PreviewOffer.PREVIEW_LARGE_PDF,
    )

    /** Keeps the player until this ViewModel is closed, the server is deleted, or the file turns out to be unplayable. */
    private suspend fun loadMedia(info: RemoteFileInfo) {
        val player = openPlayer(serverId, path)
        val isUnplayable = try {
            show { it.copy(content = MediaContent(player, FileTypes.mimeType(info.name, info.contentType))) }
            // The player holds the server's password (`INV-8`).
            val deletion = servers.servers.filter { all -> all.none { it.id == serverId } }.map { false }
            merge(deletion, player.unplayable().map { true }).first()
        } finally {
            player.release()
        }
        if (isUnplayable) {
            showOther(info, "This file is damaged, or this phone cannot play its format.")
        } else {
            show { it.copy(isClosed = true, content = null) }
        }
    }

    fun toggleWordWrap() = current.update { it.copy(wordWrap = it.wordWrap != true) }

    fun selectTab(tab: MarkdownTab) {
        if (tab == MarkdownTab.RENDERED) closeFind()
        current.update { it.copy(tab = tab) }
    }

    /** Saves the file to Downloads. Does nothing as long as its name is not known. */
    fun download() {
        val name = current.value.name.ifEmpty { return }
        viewModelScope.launch { transfers.download(RemoteRef(serverId, path), TransferKind.DOWNLOAD_FILE, name) }
    }

    // Finding text

    fun openFind() = current.update { it.copy(find = it.find ?: FindState()) }

    fun closeFind() {
        searching?.cancel()
        current.update { it.copy(find = null) }
    }

    /** Searches the whole text, whatever its size (`VIEW-03`), and jumps to the first match. */
    fun find(query: String) {
        searching?.cancel()
        val text = (current.value.content as? TextContent)?.rows?.text ?: return
        updateFind { FindState(query, matches = null, jumps = it.jumps) }
        searching = viewModelScope.launch {
            val matches = withContext(Dispatchers.Default) { findMatches(text, query) { ensureActive() } }
            updateFind { FindState(query, matches, jumps = if (matches.isEmpty()) it.jumps else it.jumps + 1) }
        }
    }

    fun findNext() = moveFind(1)

    fun findPrevious() = moveFind(-1)

    /** After the last match comes the first one. */
    private fun moveFind(step: Int) = updateFind { find ->
        val count = find.matches?.size ?: 0
        if (count == 0) find else FindState(find.query, find.matches, (find.current + step).mod(count), find.jumps + 1)
    }

    private fun updateFind(change: (FindState) -> FindState) =
        current.update { state -> state.copy(find = state.find?.let(change)) }

    // The link

    /** Looks up the link in the file's folder. The screen then uses it, and calls [finishLink]. */
    fun requestLink(target: LinkTarget) {
        if (current.value.link != null) return
        current.update { it.copy(link = LinkRequest(target)) }
        linking = viewModelScope.launch {
            val result = try {
                LinkRequest(target, link = files.linkTo(serverId, path))
            } catch (e: ServerException) {
                LinkRequest(target, error = e.error)
            }
            current.update { it.copy(link = result) }
        }
    }

    fun finishLink() {
        linking?.cancel()
        current.update { it.copy(link = null) }
    }
}
