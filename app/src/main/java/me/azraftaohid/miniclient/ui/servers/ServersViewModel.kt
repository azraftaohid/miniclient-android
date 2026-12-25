package me.azraftaohid.miniclient.ui.servers

import androidx.compose.foundation.text.input.TextFieldState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.core.TypedAddress
import me.azraftaohid.miniclient.servers.ConnectionAttempt
import me.azraftaohid.miniclient.servers.ConnectionResult
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.ServerBelongings
import me.azraftaohid.miniclient.servers.ServerConnector
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerSaver
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.servers.VerifiedServer
import me.azraftaohid.miniclient.servers.displayName

/**
 * What the user has entered for a new server, or for the saved one with [serverId].
 *
 * @property password changed by the text field itself. A new object replaces the text in the field.
 * @property showsCredentials whether the fields for the user name and password are visible
 * @property isAddressInvalid whether the last attempt failed because [address] is not one
 */
data class ServerForm(
    val serverId: String? = null,
    val name: String = "",
    val address: String = "",
    val user: String = "",
    val password: TextFieldState = TextFieldState(),
    val showsCredentials: Boolean = false,
    val isAddressInvalid: Boolean = false,
) {
    /** Leaves out everything that was typed, because it can hold a password (`INV-1`). */
    override fun toString(): String = "ServerForm($serverId)"
}

/**
 * Where a connection was started.
 *
 * @property serverId the server to update after success, or null to add a new one
 * @property newName the name from the form, or null if the connection was started from the server's card
 */
data class ConnectionSource(val serverId: String?, val newName: String?) {
    val isForm: Boolean get() = newName != null
}

/** @property source where to show [error] */
data class ConnectionFailure(val source: ConnectionSource, val error: ServerError, val address: ServerAddress)

data class ServersState(
    /** Null until they have been read. */
    val servers: List<ServerProfile>? = null,
    /** Null while the form is closed. */
    val form: ServerForm? = null,
    /** Null while nothing is connecting. */
    val connecting: ConnectionSource? = null,
    /** What the user has to decide before the connection can go on. */
    val question: ConnectionResult? = null,
    val failure: ConnectionFailure? = null,
    /** The server that the user may want to delete, and what goes with it. */
    val deleting: Pair<ServerProfile, ServerBelongings>? = null,
    /** The ID of a server that has just been connected, until the screen has opened it. */
    val connectedId: String? = null,
)

/**
 * The saved servers, and the steps to connect to one. Nothing is saved or opened before an address has
 * passed every check (`VIEW-07`).
 *
 * @param belongingsOf finds what is deleted together with a server
 * @param removeServer deletes a server and everything that is stored for it
 */
class ServersViewModel(
    private val servers: ServerStore,
    private val passwords: PasswordStore,
    private val connector: ServerConnector,
    private val saver: ServerSaver,
    private val belongingsOf: suspend (String) -> ServerBelongings,
    private val removeServer: suspend (String) -> Unit,
) : ViewModel() {
    private val current = MutableStateFlow(ServersState())
    val state: StateFlow<ServersState> = current.asStateFlow()

    private var connection: Job? = null

    /** Belongs to the connection that is running or waiting for an answer. */
    private var source: ConnectionSource? = null

    init {
        viewModelScope.launch {
            servers.servers.collect { saved -> current.update { it.copy(servers = saved) } }
        }
    }

    // The form

    fun addServer() = openForm(ServerForm())

    fun editServer(id: String) {
        viewModelScope.launch {
            val server = servers.find(id) ?: return@launch
            val password = passwords.find(id).orEmpty()
            openForm(
                ServerForm(
                    serverId = id,
                    // A name taken from the address changes with it.
                    name = server.name.takeIf { it != server.address.displayName }.orEmpty(),
                    address = server.address.url,
                    user = server.user,
                    password = TextFieldState(password),
                    showsCredentials = server.user.isNotEmpty() || password.isNotEmpty(),
                ),
            )
        }
    }

    private fun openForm(form: ServerForm?) {
        cancelConnection()
        current.update { it.copy(form = form, failure = null) }
    }

    fun closeForm() = openForm(null)

    fun changeForm(change: (ServerForm) -> ServerForm) = current.update { state ->
        val old = state.form
        val new = old?.let(change)
        state.copy(form = if (new?.address != old?.address) new?.copy(isAddressInvalid = false) else new)
    }

    /** Checks the address and saves the server. If only the name of a saved server changed, nothing is sent. */
    fun submitForm() {
        val typed = current.value.form?.let { TypedAddress.parseOrNull(it.address) }
        if (typed == null) {
            changeForm { it.copy(isAddressInvalid = true) }
            return
        }
        if (typed.user != null || typed.password != null) {
            // Moves them out of the address, where they would stay readable (`N-8`).
            changeForm {
                it.copy(
                    address = typed.text,
                    user = typed.user ?: it.user,
                    password = typed.password?.let(::TextFieldState) ?: it.password,
                    showsCredentials = true,
                )
            }
        }
        val form = current.value.form ?: return
        val password = form.password.text.toString()
        val source = ConnectionSource(form.serverId, newName = form.name.trim())
        connect(source) {
            val saved = form.serverId?.let { servers.find(it) }
            // Without a scheme, the address has to be found out again (`A-3`).
            if (saved != null && typed.scheme != null && typed.withScheme(typed.scheme) == saved.address) {
                if (form.user == saved.user && password == passwords.find(saved.id).orEmpty()) {
                    try {
                        servers.save(saved.copy(name = form.name.trim().ifEmpty { saved.address.displayName }))
                    } catch (e: ServerException) {
                        return@connect ConnectionResult.Failed(e.error, saved.address)
                    }
                    current.update { it.copy(form = null) }
                    return@connect null
                }
                connector.reconnect(saved.copy(user = form.user), password)
            } else {
                connector.connect(
                    ConnectionAttempt.of(
                        typed,
                        form.user,
                        password,
                        // The approval counts only for the host for which it was given (`INV-4`).
                        saved?.approvedCertificate.takeIf { saved?.address?.host == typed.host },
                    ),
                )
            }
        }
    }

    // Connecting

    /** Connects to a saved server. */
    fun openServer(id: String) = connect(ConnectionSource(id, newName = null)) {
        val server = servers.find(id) ?: return@connect null
        val password = passwords.find(id)
        val result = connector.reconnect(server, password.orEmpty())
        val isMissing = server.user.isNotEmpty() && password == null
        // After restoring a backup, there is a user name but no password. Then nothing was wrong.
        if (isMissing && result is ConnectionResult.EnterPassword) result.copy(wasRefused = false) else result
    }

    /** Goes on after the user agreed to use a public address without HTTPS, or approved a certificate. */
    fun accept() {
        when (val question = current.value.question) {
            is ConnectionResult.ConfirmPublicHttp -> goOn(question.ifAccepted)
            is ConnectionResult.ApproveCertificate -> goOn(question.ifApproved)
            else -> Unit
        }
    }

    fun enterPassword(user: String, password: String) {
        val question = current.value.question as? ConnectionResult.EnterPassword ?: return
        val source = source ?: return
        // If something else fails now, the form still has them.
        if (source.isForm) changeForm { it.copy(user = user, password = TextFieldState(password)) }
        connect(source) { connector.connect(question.answer(user, password)) }
    }

    /** Checks the new address of a saved server that has moved to HTTPS (Blueprint section 3.5). */
    fun updateToHttps() {
        val failure = current.value.failure ?: return
        val error = failure.error as? ServerError.NowUsesHttps ?: return
        val id = failure.source.serverId ?: return
        connect(failure.source) {
            val server = servers.find(id) ?: return@connect null
            val form = current.value.form?.takeIf { failure.source.isForm }
            connector.connect(
                ConnectionAttempt(
                    address = error.newAddress,
                    user = form?.user ?: server.user,
                    password = form?.password?.text?.toString() ?: passwords.find(id).orEmpty(),
                    approvedCertificate = server.approvedCertificate,
                ),
            )
        }
    }

    private fun goOn(attempt: ConnectionAttempt) {
        connect(source ?: return) { connector.connect(attempt) }
    }

    /** @param check returns null if there is nothing left to do */
    private fun connect(from: ConnectionSource, check: suspend () -> ConnectionResult?) {
        cancelConnection()
        source = from
        current.update { it.copy(connecting = from, failure = null) }
        connection = viewModelScope.launch {
            var result = check()
            var connectedId: String? = null
            if (result is VerifiedServer) {
                try {
                    connectedId = saver.save(from.serverId, result, from.newName)
                } catch (e: ServerException) {
                    result = ConnectionResult.Failed(e.error, result.address)
                }
            }
            // Cancelling must not be undone by a late result.
            ensureActive()
            current.update { state ->
                when (result) {
                    is VerifiedServer -> state.copy(
                        connecting = null,
                        form = if (from.isForm) null else state.form,
                        connectedId = connectedId,
                    )
                    is ConnectionResult.Failed -> state.copy(
                        connecting = null,
                        failure = ConnectionFailure(from, result.error, result.address),
                    )
                    else -> state.copy(
                        connecting = null,
                        question = result,
                        form = if (from.isForm && result is ConnectionResult.EnterPassword) {
                            state.form?.copy(showsCredentials = true)
                        } else {
                            state.form
                        },
                    )
                }
            }
        }
    }

    /** Stops the connection, or refuses what it asks for. */
    fun cancelConnection() {
        connection?.cancel()
        connection = null
        source = null
        current.update { it.copy(connecting = null, question = null) }
    }

    fun onServerOpened() = current.update { it.copy(connectedId = null) }

    // Deleting

    fun askToDelete(id: String) {
        viewModelScope.launch {
            val server = servers.find(id) ?: return@launch
            val belongings = belongingsOf(id)
            current.update { it.copy(deleting = server to belongings) }
        }
    }

    fun keepServer() = current.update { it.copy(deleting = null) }

    fun deleteServer() {
        val server = current.value.deleting?.first ?: return
        val id = server.id
        val running = connection
        if (source?.serverId == id) cancelConnection()
        current.update { state ->
            state.copy(
                deleting = null,
                form = state.form?.takeIf { it.serverId != id },
                failure = state.failure?.takeIf { it.source.serverId != id },
            )
        }
        viewModelScope.launch {
            // It may be saving the server, which must not bring it back afterwards.
            if (running?.isCancelled == true) running.join()
            try {
                removeServer(id)
            } catch (e: ServerException) {
                val failure = ConnectionFailure(ConnectionSource(id, newName = null), e.error, server.address)
                current.update { it.copy(failure = failure) }
            }
        }
    }
}
