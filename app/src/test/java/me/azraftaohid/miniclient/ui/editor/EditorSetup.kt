package me.azraftaohid.miniclient.ui.editor

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.viewModelScope
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.editing.Draft
import me.azraftaohid.miniclient.editing.FakeMiniserve
import me.azraftaohid.miniclient.editing.SaveSetup
import me.azraftaohid.miniclient.editing.quickWebServer
import me.azraftaohid.miniclient.protocol.address

/** An editor and everything behind it, with one main thread as on the phone. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class EditorSetup(root: File) : AutoCloseable {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    val nas = FakeMiniserve()
    private val server = quickWebServer(nas)
    val app = SaveSetup(root)
    private val opened = mutableListOf<EditorViewModel>()
    private val screens = CoroutineScope(main + Job())

    init {
        Dispatchers.setMain(main)
        server.start()
        runBlocking { app.addServer(server.address()) }
    }

    fun <T> onMain(block: () -> T): T = runBlocking(main) { block().also { Snapshot.sendApplyNotifications() } }

    fun launcher() = EditorLauncher(app.drafts, screens)

    fun open(draftId: String): EditorViewModel = onMain {
        EditorViewModel(draftId, app.drafts, app.files, app.saver, app.servers, app.settings).also(opened::add)
    }

    /** Opens a file of the server for editing. */
    fun edit(name: String): EditorViewModel =
        open(runBlocking { app.drafts.createUnloaded(ref(name), isSymlink = false) }.id)

    fun drafts(): List<Draft> = runBlocking { app.drafts.listFor("a") }

    /** The only draft on the disk. */
    fun draft(): Draft = drafts().single()

    fun <T : Any> eventually(what: String, find: () -> T?): T = runBlocking {
        var found = find()
        withTimeout(10_000) {
            while (found == null) {
                delay(10)
                found = find()
            }
        }
        checkNotNull(found) { what }
    }

    /** As if Android had killed the app: nothing is written any more. */
    fun kill(viewModel: EditorViewModel) {
        onMain { viewModel.viewModelScope.cancel() }
        // The next process does not know which editors were open.
        drafts().forEach { app.drafts.setOpen(it.id, false) }
    }

    fun EditorViewModel.await(condition: (EditorState) -> Boolean): EditorState =
        runBlocking { withTimeout(10_000) { state.first(condition) } }

    fun EditorViewModel.awaitText(): EditorContent.Editable =
        await { it.content is EditorContent.Editable }.content as EditorContent.Editable

    fun EditorViewModel.type(text: String) {
        val field = awaitText().text
        onMain { field.setTextAndPlaceCursorAtEnd(text) }
    }

    fun EditorViewModel.rename(name: String) {
        val field: TextFieldState = awaitText().name
        onMain { field.setTextAndPlaceCursorAtEnd(name) }
    }

    /** Saves, and waits for the end of it. */
    fun EditorViewModel.saveNow(): EditorState {
        onMain { save() }
        return await { !it.isSaving }
    }

    override fun close() {
        onMain { opened.forEach { it.viewModelScope.cancel() } }
        screens.cancel()
        app.close()
        runBlocking { app.awaitClosed() }
        server.close()
        Dispatchers.resetMain()
        main.close()
    }
}

internal fun ref(name: String) = RemoteRef("a", RemotePath(listOf(name)))
