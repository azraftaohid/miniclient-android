package me.azraftaohid.miniclient.ui.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.azraftaohid.miniclient.core.ArchiveFormat
import me.azraftaohid.miniclient.core.FileTypes
import me.azraftaohid.miniclient.core.Limits
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.core.Sorting
import me.azraftaohid.miniclient.core.ViewerKind
import me.azraftaohid.miniclient.editing.DraftStore
import me.azraftaohid.miniclient.files.RemoteEntry
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.files.RemotePage
import me.azraftaohid.miniclient.servers.ConnectionAttempt
import me.azraftaohid.miniclient.servers.ConnectionResult
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.ServerConnector
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerSaver
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.servers.VerifiedServer
import me.azraftaohid.miniclient.storage.BrowseDensity
import me.azraftaohid.miniclient.storage.Settings
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.transfers.TransferEngine
import me.azraftaohid.miniclient.transfers.TransferKind
import me.azraftaohid.miniclient.transfers.UploadSources
import me.azraftaohid.miniclient.ui.editor.EditorLauncher
import me.azraftaohid.miniclient.ui.markdown.MarkdownSource

/**
 * The README of the folder. The server's own rendering of it is not used (`B-23`).
 *
 * @property text null if it cannot be shown
 * @property markdown null for plain text
 * @property error why there is no [text]
 */
class Readme(
    val path: RemotePath,
    val text: String?,
    val markdown: MarkdownSource?,
    val error: ServerError? = null,
)

/** Something that the user is about to do in this folder. The error of the last attempt stays with it. */
sealed interface FolderAction {
    val isRunning: Boolean
    val error: ServerError?

    data class NewFolder(override val isRunning: Boolean = false, override val error: ServerError? = null) : FolderAction

    /** Waits for the user to confirm it (`INV-12`). */
    data class Delete(
        val entry: RemoteEntry,
        override val isRunning: Boolean = false,
        override val error: ServerError? = null,
    ) : FolderAction
}

data class BrowseFailure(val error: ServerError, val address: ServerAddress)

/**
 * @property server null until it has been read
 * @property isClosed whether no server is open, or it was deleted
 * @property path null until the saved address has been found below the server's root
 * @property startPath where the server's saved address is, or null as long as nobody knows
 * @property page stays visible while it is loaded again, and if that fails
 * @property pageSorting how the server sorted [page]
 * @property sorting what the user chose, or null until it has been read
 * @property hideDotfiles whether entries starting with a dot are hidden in this folder
 * @property density how tightly folder entries are laid out
 * @property filter null while the filter bar is closed
 * @property question what the user has to decide before the folder can be loaded
 * @property folderSizes by name, if the server calculates them (`R-7`)
 * @property readme null until it has been read, or if there is none (`R-9`)
 * @property action null while no dialog for an action is open
 */
data class BrowseState(
    val server: ServerProfile? = null,
    val isClosed: Boolean = false,
    val path: RemotePath? = null,
    val startPath: RemotePath? = null,
    val page: RemotePage? = null,
    val pageSorting: Sorting? = null,
    val sorting: Sorting? = null,
    val hideDotfiles: Boolean = false,
    val density: BrowseDensity = BrowseDensity.DEFAULT,
    val filter: String? = null,
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val failure: BrowseFailure? = null,
    val question: ConnectionResult? = null,
    val folderSizes: Map<String, String> = emptyMap(),
    val readme: Readme? = null,
    val action: FolderAction? = null,
) {
    /** How many entries in the current folder start with a dot. */
    val dotfileCount: Int
        get() = (page as? RemotePage.Folder)?.entries.orEmpty().count { it.name.startsWith('.') }

    /** The items to show. An empty filter always means all of them (`PROT-06`). */
    fun visibleEntries(): List<RemoteEntry> {
        val entries = (page as? RemotePage.Folder)?.entries.orEmpty()
        val shown = if (hideDotfiles) entries.filterNot { it.name.startsWith('.') } else entries
        val text = filter.orEmpty().trim()
        val matching = if (text.isEmpty()) shown else shown.filter { it.name.contains(text, ignoreCase = true) }
        return if (sorting?.foldersFirst == true) matching.sortedBy { !it.isFolder } else matching
    }
}

/**
 * One folder of a server. Every folder in the history has its own (`M-8`).
 *
 * @param serverId null if no server is open
 * @param folder null for the server's saved address
 */
class BrowseViewModel(
    private val serverId: String?,
    private val folder: RemotePath?,
    private val files: RemoteFiles,
    private val servers: ServerStore,
    private val passwords: PasswordStore,
    private val settings: SettingsStore,
    private val connector: ServerConnector,
    private val saver: ServerSaver,
    drafts: DraftStore,
    private val transfers: TransferEngine,
    sources: UploadSources,
) : ViewModel() {
    internal val editor = EditorLauncher(drafts, viewModelScope)
    internal val uploads = UploadLauncher(transfers, sources, viewModelScope)

    private val current = MutableStateFlow(BrowseState(isClosed = serverId == null, path = folder))
    val state: StateFlow<BrowseState> = current.asStateFlow()

    /** The load or connection that is running. Only this one may change what is shown (`VIEW-06`). */
    private var work: Job? = null
    private var sizing: Job? = null
    private var dotfolderSizing: Job? = null
    private var reading: Job? = null
    private var acting: Job? = null
    private var isMarkedConnected = false

    init {
        if (serverId != null) {
            viewModelScope.launch { followServer(serverId) }
            viewModelScope.launch { followHideDotfiles() }
            viewModelScope.launch { followSorting() }
            viewModelScope.launch { followDensity() }
            viewModelScope.launch {
                files.changedFolders.collect { changed ->
                    val path = current.value.path
                    if (changed.serverId == serverId && (path == null || changed.path == path)) load()
                }
            }
        }
    }

    private suspend fun followServer(id: String) = servers.servers.map { all -> all.find { it.id == id } }
        .distinctUntilChanged()
        .collect { server ->
            if (server == null) {
                listOf(work, sizing, dotfolderSizing, reading, acting).forEach { it?.cancel() }
                current.update { BrowseState(isClosed = true) }
            } else {
                current.update { it.copy(server = server) }
            }
        }

    private suspend fun followSorting() = settings.settings.map { it.sorting }.distinctUntilChanged().collect { new ->
        val old = current.value.sorting
        current.update { it.copy(sorting = new) }
        // The app puts folders first by itself.
        if (old?.field != new.field || old.direction != new.direction) load()
    }

    private suspend fun followDensity() = settings.settings.map { it.browseDensity }.distinctUntilChanged().collect { new ->
        current.update { it.copy(density = new) }
    }

    private suspend fun followHideDotfiles() =
        settings.settings.map { it.hideDotfiles }.distinctUntilChanged().collect { new ->
            val old = current.value.hideDotfiles
            current.update { it.copy(hideDotfiles = new) }
            if (new) {
                dotfolderSizing?.cancel()
            } else if (old) {
                loadMissingDotfolderSizes()
            }
        }

    // Loading

    /** Loads the folder again. What is shown stays until the answer arrives. */
    fun refresh() = load(isRefresh = true)

    private fun load(isRefresh: Boolean = false) {
        val id = serverId ?: return
        val sorting = current.value.sorting ?: return
        if (current.value.isClosed) return
        start(isRefresh) { loadPage(id, sorting) }
    }

    private suspend fun loadPage(id: String, sorting: Sorting) {
        val page = try {
            files.open(id, folder, sorting)
        } catch (e: ServerException) {
            fail(id, e.error)
            return
        }
        // Only opening the server counts, not every folder in it.
        if (folder == null && !isMarkedConnected) {
            servers.markConnected(id)
            isMarkedConnected = true
        }
        val startPath = findStartPath(id)
        finish {
            it.copy(
                page = page,
                pageSorting = sorting,
                path = (page as? RemotePage.Folder)?.path ?: it.path,
                startPath = startPath,
                failure = null,
            )
        }
        reading?.cancel()
        if (page is RemotePage.Folder) {
            loadSizes(id, page)
            loadReadme(id, page)
        }
    }

    /** Reads the README once for every time the folder is loaded. The old one stays until the new one arrives. */
    private fun loadReadme(id: String, page: RemotePage.Folder) {
        val path = page.readmeName?.let(page.path::child)
        if (path == null) {
            current.update { it.copy(readme = null) }
            return
        }
        reading = viewModelScope.launch {
            val isMarkdown = FileTypes.viewerKind(path.segments.last()) == ViewerKind.MARKDOWN
            val source = if (isMarkdown) MarkdownSource(files, id, path) else null
            val readme = try {
                Readme(path, files.readText(id, path, Limits.RENDER_MARKDOWN).text, source)
            } catch (e: ServerException) {
                Readme(path, text = null, source, e.error)
            }
            ensureActive()
            current.update { it.copy(readme = readme) }
        }
    }

    private fun loadSizes(id: String, page: RemotePage.Folder) {
        sizing?.cancel()
        dotfolderSizing?.cancel()
        val api = page.sizeApiPath ?: return
        val hide = current.value.hideDotfiles
        val folders = page.entries
            .filter { it.isFolder && (!hide || !it.name.startsWith('.')) }
            .map { page.path.child(it.name) }
        if (folders.isEmpty()) return
        sizing = viewModelScope.launch { resolveSizes(id, api, folders) }
    }

    private fun loadMissingDotfolderSizes() {
        val id = serverId ?: return
        val page = current.value.page as? RemotePage.Folder ?: return
        val api = page.sizeApiPath ?: return
        val known = current.value.folderSizes
        val missing = page.entries
            .filter { it.isFolder && it.name.startsWith('.') && it.name !in known }
            .map { page.path.child(it.name) }
        if (missing.isEmpty()) return
        dotfolderSizing?.cancel()
        dotfolderSizing = viewModelScope.launch { resolveSizes(id, api, missing) }
    }

    private suspend fun resolveSizes(id: String, api: String, folders: List<RemotePath>) {
        try {
            files.resolveFolderSizes(id, api, folders).collect { (path, size) ->
                current.update { it.copy(folderSizes = it.folderSizes + (path.segments.last() to size)) }
            }
        } catch (_: ServerException) {
            // The folder is usable without them.
        }
    }

    private suspend fun fail(id: String, error: ServerError) {
        val server = servers.find(id) ?: return
        when (error) {
            // The error alone has no certificate to approve, so this asks the server again.
            is ServerError.CertificateProblem -> show(connector.reconnect(server, passwords.find(id).orEmpty()))
            ServerError.PasswordRequired, ServerError.WrongPassword -> {
                val question = passwordQuestion(server, error)
                finish { it.copy(failure = BrowseFailure(error, server.address), question = question) }
            }
            else -> {
                val startPath = findStartPath(id)
                finish { it.copy(failure = BrowseFailure(error, server.address), startPath = startPath) }
            }
        }
    }

    private suspend fun findStartPath(id: String): RemotePath? = servers.find(id)?.let(files::startPathOf)

    private suspend fun passwordQuestion(server: ServerProfile, error: ServerError) = ConnectionResult.EnterPassword(
        // After restoring a backup, there is a user name but no password. Then nothing was wrong.
        wasRefused = error == ServerError.WrongPassword && (server.user.isEmpty() || passwords.find(server.id) != null),
        attempt = ConnectionAttempt(server.address, user = server.user),
    )

    /** Replaces the work that is running. The old one then changes nothing any more (`VIEW-06`). */
    private fun start(isRefresh: Boolean = false, block: suspend () -> Unit) {
        work?.cancel()
        current.update { it.copy(isLoading = true, isRefreshing = isRefresh, question = null) }
        work = viewModelScope.launch { block() }
    }

    /** Shows the result of the current work, unless something has replaced it. */
    private suspend fun finish(change: (BrowseState) -> BrowseState) {
        currentCoroutineContext().ensureActive()
        current.update { change(it).copy(isLoading = false, isRefreshing = false) }
    }

    // Connecting again

    /** Tries the new password, and saves it if the server accepts it. */
    fun enterPassword(user: String, password: String) {
        if (current.value.question !is ConnectionResult.EnterPassword) return
        connect { connector.reconnect(it.copy(user = user), password) }
    }

    /** Goes on after the user approved a certificate, or agreed to use a public address without HTTPS. */
    fun accept() {
        val attempt = when (val question = current.value.question) {
            is ConnectionResult.ConfirmPublicHttp -> question.ifAccepted
            is ConnectionResult.ApproveCertificate -> question.ifApproved
            else -> return
        }
        connect { connector.connect(attempt) }
    }

    /** Leaves the question open. Trying again asks it once more. */
    fun dismissQuestion() = current.update { it.copy(question = null) }

    /** Checks the new address of a server that has moved to HTTPS, and saves it (Blueprint section 3.5). */
    fun updateToHttps() {
        val error = current.value.failure?.error as? ServerError.NowUsesHttps ?: return
        connect { server ->
            connector.connect(
                ConnectionAttempt(
                    address = error.newAddress,
                    user = server.user,
                    password = passwords.find(server.id).orEmpty(),
                    approvedCertificate = server.approvedCertificate,
                ),
            )
        }
    }

    private fun connect(check: suspend (ServerProfile) -> ConnectionResult) {
        val id = serverId ?: return
        start { servers.find(id)?.let { show(check(it)) } }
    }

    private suspend fun show(result: ConnectionResult) {
        val id = serverId ?: return
        when (result) {
            is VerifiedServer -> {
                currentCoroutineContext().ensureActive()
                try {
                    saver.save(id, result)
                } catch (e: ServerException) {
                    finish { it.copy(failure = BrowseFailure(e.error, result.address)) }
                    return
                }
                files.startConnection(id)
                loadPage(id, current.value.sorting ?: Sorting())
            }
            is ConnectionResult.Failed ->
                finish { it.copy(failure = BrowseFailure(result.error, result.address)) }
            is ConnectionResult.ApproveCertificate -> finish {
                it.copy(failure = BrowseFailure(result.problem, result.ifApproved.address), question = result)
            }
            is ConnectionResult.EnterPassword -> {
                val error = if (result.wasRefused) ServerError.WrongPassword else ServerError.PasswordRequired
                finish { it.copy(failure = BrowseFailure(error, result.attempt.address), question = result) }
            }
            is ConnectionResult.ConfirmPublicHttp -> finish { it.copy(question = result) }
        }
    }

    // Changing the folder

    fun askForNewFolder() = current.update { it.copy(action = FolderAction.NewFolder()) }

    fun createFolder(name: String) {
        if (current.value.action !is FolderAction.NewFolder) return
        act(FolderAction.NewFolder(isRunning = true), { FolderAction.NewFolder(error = it) }) { id, folder ->
            files.createFolder(id, folder, name)
        }
    }

    /** Deletes nothing yet. [confirmDelete] does (`INV-12`). */
    fun askToDelete(entry: RemoteEntry) = current.update { it.copy(action = FolderAction.Delete(entry)) }

    fun confirmDelete() {
        val entry = (current.value.action as? FolderAction.Delete)?.entry ?: return
        act(FolderAction.Delete(entry, isRunning = true), { FolderAction.Delete(entry, error = it) }) { id, folder ->
            files.deleteEntry(id, folder.child(entry.name))
        }
    }

    /** Closes the dialog. A change that is already running is stopped, if the server has not made it yet. */
    fun dismissAction() {
        acting?.cancel()
        current.update { it.copy(action = null) }
    }

    /** The folder loads again through [RemoteFiles.changedFolders], not from here. */
    private fun act(
        running: FolderAction,
        failed: (ServerError) -> FolderAction,
        change: suspend (serverId: String, folder: RemotePath) -> Unit,
    ) {
        val id = serverId ?: return
        val folder = (current.value.page as? RemotePage.Folder)?.path ?: return
        if (current.value.action?.isRunning == true) return
        current.update { it.copy(action = running) }
        acting = viewModelScope.launch {
            val error = try {
                change(id, folder)
                null
            } catch (e: ServerException) {
                e.error
            }
            ensureActive()
            current.update { it.copy(action = error?.let(failed)) }
        }
    }

    // Editing

    /** Starts a new text file in this folder. */
    fun createFile() {
        val folder = current.value.page as? RemotePage.Folder ?: return
        editor.createFile(RemoteRef(serverId ?: return, folder.path), folder.entries.mapTo(mutableSetOf()) { it.name })
    }

    fun edit(entry: RemoteEntry) {
        val folder = current.value.page as? RemotePage.Folder ?: return
        editor.edit(RemoteRef(serverId ?: return, folder.path.child(entry.name)), entry.isSymlink)
    }

    // Transfers

    fun download(entry: RemoteEntry) {
        val folder = current.value.page as? RemotePage.Folder ?: return
        download(TransferKind.DOWNLOAD_FILE, folder.path.child(entry.name), entry.name)
    }

    /** Downloads this folder with everything in it. */
    fun downloadArchive(format: ArchiveFormat) {
        val folder = current.value.page as? RemotePage.Folder ?: return
        download(TransferKind.of(format), folder.path, nameFor(folder.path))
    }

    /** Downloads the file or the web page that is here instead of a folder. */
    fun downloadPage() {
        // The root stands for the saved address, if that leads to something else than a folder.
        val path = current.value.path ?: RemotePath.ROOT
        when (val page = current.value.page) {
            is RemotePage.SingleFile -> download(TransferKind.DOWNLOAD_FILE, path, page.name)
            is RemotePage.Website -> download(TransferKind.DOWNLOAD_PAGE, path, nameFor(path) + ".html")
            else -> Unit
        }
    }

    private fun download(kind: TransferKind, path: RemotePath, name: String) {
        val id = serverId ?: return
        viewModelScope.launch { transfers.download(RemoteRef(id, path), kind, name) }
    }

    /** What to call a folder on the phone. The root has no name, and the server's can contain anything. */
    private fun nameFor(folder: RemotePath): String =
        folder.name ?: current.value.server?.name.orEmpty().replace(Regex("""[/\\\p{Cntrl}]"""), "_").ifBlank { "Server" }

    /** @param files addresses of files that the user has just chosen */
    fun upload(files: List<String>) {
        val folder = current.value.page as? RemotePage.Folder ?: return
        val names = folder.entries.mapTo(mutableSetOf()) { it.name }
        if (files.isNotEmpty()) uploads.start(files, RemoteRef(serverId ?: return, folder.path), names)
    }

    // Sorting, density and filtering

    fun setSorting(change: (Sorting) -> Sorting) = updateSettings { it.copy(sorting = change(it.sorting)) }

    fun setHideDotfiles(hide: Boolean) = updateSettings { it.copy(hideDotfiles = hide) }

    fun setDensity(density: BrowseDensity) = updateSettings { it.copy(browseDensity = density) }

    private fun updateSettings(change: (Settings) -> Settings) {
        viewModelScope.launch {
            try {
                settings.update(change)
            } catch (e: ServerException) {
                current.update { state ->
                    state.copy(failure = state.server?.let { BrowseFailure(e.error, it.address) } ?: state.failure)
                }
            }
        }
    }

    fun setFilter(text: String) = current.update { it.copy(filter = text) }

    /** Opens the filter bar, or closes it and shows everything again. */
    fun toggleFilter() = current.update { it.copy(filter = if (it.filter == null) "" else null) }
}
