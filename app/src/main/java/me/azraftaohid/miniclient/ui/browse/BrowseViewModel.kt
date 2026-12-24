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
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.core.Sorting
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
import me.azraftaohid.miniclient.storage.SettingsStore

data class BrowseFailure(val error: ServerError, val address: ServerAddress)

/**
 * @property server null until it has been read
 * @property isClosed whether no server is open, or it was deleted
 * @property path null until the saved address has been found below the server's root
 * @property startPath where the server's saved address is, or null as long as nobody knows
 * @property page stays visible while it is loaded again, and if that fails
 * @property pageSorting how the server sorted [page]
 * @property sorting what the user chose, or null until it has been read
 * @property filter null while the filter bar is closed
 * @property question what the user has to decide before the folder can be loaded
 */
data class BrowseState(
    val server: ServerProfile? = null,
    val isClosed: Boolean = false,
    val path: RemotePath? = null,
    val startPath: RemotePath? = null,
    val page: RemotePage? = null,
    val pageSorting: Sorting? = null,
    val sorting: Sorting? = null,
    val filter: String? = null,
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val failure: BrowseFailure? = null,
    val question: ConnectionResult? = null,
) {
    /** The items to show. An empty filter always means all of them (`PROT-06`). */
    fun visibleEntries(): List<RemoteEntry> {
        val entries = (page as? RemotePage.Folder)?.entries.orEmpty()
        val text = filter.orEmpty().trim()
        val matching = if (text.isEmpty()) entries else entries.filter { it.name.contains(text, ignoreCase = true) }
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
) : ViewModel() {
    private val current = MutableStateFlow(BrowseState(isClosed = serverId == null, path = folder))
    val state: StateFlow<BrowseState> = current.asStateFlow()

    /** The load or connection that is running. Only this one may change what is shown (`VIEW-06`). */
    private var work: Job? = null
    private var isMarkedConnected = false

    init {
        if (serverId != null) {
            viewModelScope.launch { followServer(serverId) }
            viewModelScope.launch { followSorting() }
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
                work?.cancel()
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
                saver.save(id, result)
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

    // Sorting and filtering

    fun setSorting(change: (Sorting) -> Sorting) {
        viewModelScope.launch { settings.update { it.copy(sorting = change(it.sorting)) } }
    }

    fun setFilter(text: String) = current.update { it.copy(filter = text) }

    /** Opens the filter bar, or closes it and shows everything again. */
    fun toggleFilter() = current.update { it.copy(filter = if (it.filter == null) "" else null) }
}
