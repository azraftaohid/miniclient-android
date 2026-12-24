package me.azraftaohid.miniclient.ui.viewer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.azraftaohid.miniclient.core.FileTypes
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.storage.SettingsStore

/**
 * @property tokens what to color, in order. Empty until they are found, and for long texts.
 * @property isEditable false if the text is not UTF-8 (`A-6`)
 */
internal class TextContent(
    val rows: TextRows,
    val language: String,
    val isEditable: Boolean,
    val tokens: List<Token> = emptyList(),
)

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

/** The link that the user wants to share. */
internal sealed interface Sharing {
    data object Searching : Sharing
    data class Ready(val link: String) : Sharing
    data class Failed(val error: ServerError) : Sharing
}

internal data class ViewerFailure(val error: ServerError, val address: ServerAddress)

/**
 * @property isClosed whether the server was deleted
 * @property content null until the file has been read
 * @property wordWrap null until the setting has been read. Changing it here does not change the setting.
 * @property find null while the find bar is closed
 * @property sharing null unless the user has just asked for the link
 */
internal data class ViewerState(
    val name: String,
    val isClosed: Boolean = false,
    val isLoading: Boolean = false,
    val content: TextContent? = null,
    val failure: ViewerFailure? = null,
    val wordWrap: Boolean? = null,
    val lineNumbers: Boolean = true,
    val find: FindState? = null,
    val sharing: Sharing? = null,
)

/** One open file. It is read once, when this is created, and not again after a rotation (`INV-23`). */
class ViewerViewModel(
    private val serverId: String,
    private val path: RemotePath,
    private val files: RemoteFiles,
    private val servers: ServerStore,
    private val settings: SettingsStore,
) : ViewModel() {
    private val current = MutableStateFlow(ViewerState(name = path.name.orEmpty()))
    internal val state: StateFlow<ViewerState> = current.asStateFlow()

    private var loading: Job? = null
    private var searching: Job? = null
    private var sharing: Job? = null

    init {
        load()
        viewModelScope.launch {
            settings.settings.collect { new ->
                current.update { it.copy(lineNumbers = new.lineNumbers, wordWrap = it.wordWrap ?: new.wordWrap) }
            }
        }
    }

    /** Reads the file. Call this again only after a failure. */
    fun load() {
        loading?.cancel()
        current.update { it.copy(isLoading = true, failure = null) }
        loading = viewModelScope.launch {
            try {
                loadText()
            } catch (e: ServerException) {
                val address = servers.find(serverId)?.address
                ensureActive()
                current.update {
                    it.copy(
                        isLoading = false,
                        isClosed = address == null,
                        failure = address?.let { known -> ViewerFailure(e.error, known) },
                    )
                }
            }
        }
    }

    private suspend fun loadText() {
        val file = files.readText(serverId, path)
        val language = FileTypes.language(current.value.name)
        val rows = withContext(Dispatchers.Default) { TextRows(file.text) }
        current.update { it.copy(isLoading = false, content = TextContent(rows, language, file.isEditable)) }
        // The text is readable before it has its colors.
        val tokens = withContext(Dispatchers.Default) { SyntaxHighlighter.tokens(file.text, language) }
        current.update { it.copy(content = TextContent(rows, language, file.isEditable, tokens)) }
    }

    fun toggleWordWrap() = current.update { it.copy(wordWrap = it.wordWrap != true) }

    // Finding text

    fun openFind() = current.update { it.copy(find = it.find ?: FindState()) }

    fun closeFind() {
        searching?.cancel()
        current.update { it.copy(find = null) }
    }

    /** Searches the whole text, whatever its size (`VIEW-03`), and jumps to the first match. */
    fun find(query: String) {
        searching?.cancel()
        val text = current.value.content?.rows?.text ?: return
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

    // Sharing

    /** Looks up the link in the file's folder. The screen then shares it, and calls [finishSharing]. */
    fun share() {
        if (current.value.sharing != null) return
        current.update { it.copy(sharing = Sharing.Searching) }
        sharing = viewModelScope.launch {
            val result = try {
                Sharing.Ready(files.linkTo(serverId, path))
            } catch (e: ServerException) {
                Sharing.Failed(e.error)
            }
            current.update { it.copy(sharing = result) }
        }
    }

    fun finishSharing() {
        sharing?.cancel()
        current.update { it.copy(sharing = null) }
    }
}
