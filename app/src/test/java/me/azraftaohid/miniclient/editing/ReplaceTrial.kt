package me.azraftaohid.miniclient.editing

import java.io.Closeable
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.core.extensionOf
import me.azraftaohid.miniclient.core.renamedUploadName
import mockwebserver3.MockResponse
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.rules.TemporaryFolder

/** For the phones. The app waits for the disk before every request, which takes no time in memory. */
internal fun folderInMemory() = TemporaryFolder(File("/dev/shm").takeIf { it.canWrite() })

/** A random UUID (version 4), which is the name of every temporary file, apart from its extension. */
internal const val RANDOM_NAME = "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"

/** Before or after the server acts on a request. */
internal enum class Moment { BEFORE, AFTER }

/** @property request counts the requests of one call, from 0. A request that OkHttp sends again counts again. */
internal data class Point(val request: Int, val moment: Moment)

/** The copy of a guarded replace: a file with a temporary name, or the one that a normal save has left (`B-6`). */
internal enum class Entry { TEMPORARY_NAME, RENAMED_COPY }

/**
 * Runs [block] at every point of a call, until it returns false because the call has no such request. So a test
 * discovers the requests by itself, and strikes at all of them.
 */
internal suspend fun forEveryPoint(block: suspend (Point) -> Boolean) {
    for (request in 0..MOST_REQUESTS) for (moment in Moment.entries) if (!block(Point(request, moment))) return
    throw AssertionError("This never ends")
}

/**
 * Like [forEveryPoint], for something that happens on the server while the app is running. The app cannot tell whether
 * this was after one request or before the next one, so each of these gaps needs only one trial.
 */
internal suspend fun forEveryGap(block: suspend (Point) -> Boolean) = forEveryPoint { point ->
    (point.request > 0 && point.moment == Moment.BEFORE) || block(point)
}

private const val MOST_REQUESTS = 40

/**
 * One guarded replace of the file [name], in a folder with other files. A fault can strike at each of its requests.
 *
 * Before and after every request, the trial looks at the files that are really in the folder, and at the draft that is
 * really on the disk. It notes every violation of `INV-12` and `INV-13` in [problems], and every copy that the app
 * leaves behind without a word, or names although it is gone.
 *
 * @param server shows [folder]
 * @param phone the app's own folder
 */
internal class ReplaceTrial(
    private val server: WatchedServer,
    private val address: ServerAddress,
    private val folder: RemotePath,
    private val phone: File,
    val name: String,
    private val old: String = "old",
    private val new: String = "new",
) : Closeable {
    val target = folder.child(name)

    /** What the name of a copy ends with: the extension of the file, unless this makes it too long. */
    private val extension = extensionOf(name).takeIf { (OTHER_NAME + it).toByteArray().size <= LONGEST_NAME }.orEmpty()

    /** Files of other people. They look like copies that this replace could have made, and hold the same text. */
    private val others = mapOf(renamedUploadName(name, 1) to new, OTHER_NAME + extension to new, "b.txt" to "b")
        .filterKeys { it.toByteArray().size <= LONGEST_NAME }

    private var app = SaveSetup(phone)
    private var draftId = ""
    lateinit var question: SaveResult.NeedsGuardedReplace
        private set

    /** Everything that was wrong so far. */
    val problems: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** The copies of which the app has said that they are still on the server. */
    val leftovers: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    /** The name of a copy that is not one of [others]. */
    private val temporaryName = Regex("(?!$OTHER_NAME)$RANDOM_NAME" + Regex.escape(extension))

    /** What the app has asked for since the question. The name of its copy is always `copy`. */
    val log: List<String> get() = server.log.map { it.replace(temporaryName, "copy") }

    init {
        server.change(name, old)
        others.forEach(server::change)
        server.before = ::beforeActing
        server.instead = { strikingAnswer ?: if (isLost) lostAnswer() else null }
        server.answer = ::afterActing
    }

    override fun close() {
        app.close()
        server.awaitIdle()
    }

    override fun toString(): String {
        val draft = runBlocking { draft() }
        val phone = "journal ${draft?.journal}, leftovers ${draft?.leftovers}"
        return "requests $log, files ${files()}, $phone, problems $problems"
    }

    // What the user does

    /** Edits the file, up to the question that [replace] answers with yes. */
    suspend fun open(entry: Entry) {
        app.addServer(address)
        draftId = app.edit(target).id
        question = when (entry) {
            Entry.TEMPORARY_NAME -> SaveResult.NeedsGuardedReplace(target, versionOf(old))
            Entry.RENAMED_COPY -> (app.saver.save(draftId, new) as SaveResult.StoredAsRenamedCopy).replaceOriginal()
        }
        server.log.clear()
    }

    suspend fun replace(): SaveResult = onlyReplacing { app.saver.replace(draftId, new, question) }

    suspend fun recover(): SaveResult? = onlyReplacing { app.saver.recoverInterruptedReplace(draftId) }

    /** The editor writes a newer text to the draft, which the user has not agreed to save yet. */
    suspend fun type(text: String) {
        typed = text
        app.drafts.updateText(draftId, text)
    }

    suspend fun save(text: String = new): SaveResult {
        complete += text
        return app.saver.save(draftId, text)
    }

    /** @param isElsewhere into another folder. The fake server keeps the files of both together, but not the lists. */
    suspend fun saveAs(name: String, text: String = new, isElsewhere: Boolean = false): SaveResult {
        complete += text
        targets += name
        val folder = if (isElsewhere) folder.child("elsewhere") else folder
        return app.saver.saveAs(draftId, text, folder.child(name))
    }

    /**
     * Says yes to every question, until the text is saved. Saves it as `c.txt` if the app offers nothing else, or
     * cannot go on.
     *
     * @param first the first question, or null to begin with a save. If the text is saved already, nothing happens.
     */
    suspend fun agreeUntilSaved(first: SaveResult? = null, text: String = new): SaveResult.Saved {
        complete += text
        var last = first
        repeat(6) { round ->
            (last as? SaveResult.Saved)?.let { return it }
            val question = last
            last = attempt {
                when (question) {
                    is SaveResult.Conflict -> {
                        question.target.name?.let { theirs -= it }
                        app.saver.overwrite(draftId, text, question)
                    }
                    is SaveResult.NeedsGuardedReplace -> app.saver.replace(draftId, text, question)
                    is SaveResult.StoredAsRenamedCopy if question.canDelete ->
                        app.saver.replace(draftId, text, question.replaceOriginal())
                    is SaveResult.ReplaceInterrupted -> if (round < 2) recover() else saveAs("c.txt", text)
                    is SaveResult.SaveAsOnly -> saveAs("c.txt", text)
                    else -> save(text)
                }
            }.result
        }
        return last as? SaveResult.Saved ?: throw AssertionError("The user cannot save the text: $last")
    }

    // What the server and the phone hold

    fun files(): Map<String, String> = server.contents()

    /** The draft on the disk. */
    suspend fun draft(): Draft? = if (draftId.isEmpty()) null else app.storedDraft(draftId)

    /** What the draft remembers of a guarded replace, or else of a normal save. */
    private val Draft.journal: ActiveSave? get() = unfinishedReplace ?: activeSave

    val copyName: String? get() = runBlocking { draft() }?.journal?.copy?.name

    /** Whether the app knows that the copy was complete. If not, the copy can be an upload that was cut off. */
    val wasCopyComplete: Boolean
        get() {
            val isRecorded = runBlocking { draft() }?.journal?.let { it.copy != null && it.step > SaveStep.UPLOAD_COPY }
            // Or the answer that tells it is on its way.
            val isToldNow = striking == Moment.AFTER && server.log.last() == "read $copyName"
            return isRecorded == true || isToldNow || seen[copyName.orEmpty()] == new
        }

    /** Everything that decides how the app goes on after a kill: the files, and the draft without its random parts. */
    suspend fun state(): Any {
        fun plain(text: String) = text.replace(temporaryName, "copy")
        val draft = draft()?.copy(id = "", changedAt = 0)
        return files().mapKeys { plain(it.key) } to plain("$draft")
    }

    /** The file holds the text. Nothing else is left or has changed, and the draft has nothing more to do. */
    suspend fun assertFinished(text: String = new) {
        // One whose delete was not answered can be gone.
        assertEquals(others + (name to text), files() - leftovers)
        val draft = requireNotNull(draft())
        val document = draft.document.copy(text = text)
        val expected = Draft(draftId, "a", target, document, hash(text), changedAt = draft.changedAt)
        assertEquals(expected, draft.copy(leftovers = draft.leftovers.filter { it.segments.last() !in leftovers }))
    }

    /** Every copy that the app has made is gone, or the app has said that it is still there. */
    fun assertNothingUntold() {
        val untold = (files().keys - others.keys - leftovers - targets - MOVED).filter(::isCopy)
        assertEquals("The app has left these files on the server and tells nobody", emptyList<String>(), untold)
    }

    /** Whether the file is still a copy: nobody has written anything else into it, or linked it with the target. */
    private fun isCopy(name: String): Boolean {
        val content = files()[name] ?: return false
        val isOurs = content in complete - old || new.startsWith(content)
        return isOurs && name !in linked && name !in theirs.keys
    }

    /** The file holds [content] as before the replace. Nothing is left of the replace except the text in the draft. */
    suspend fun assertStopped(content: String = old) {
        assertEquals(others + (name to content), files())
        assertSafeOnPhone()
        assertNull(draft()?.journal)
    }

    /** The draft has the text. It says that it is saved only if the app has once seen the text in the file. */
    suspend fun assertSafeOnPhone() {
        val draft = requireNotNull(draft())
        assertEquals(typed, draft.document.text)
        assertTrue("The draft says that it is saved", draft.isDirty || hasSeenNew)
    }

    /** What the app says is true, and it says what the user has to know. */
    suspend fun assertHonest(attempt: Attempt) {
        val result = attempt.result
        if (result is SaveResult.Saved) {
            // INV-14. Somebody can have changed the file again since then.
            assertEquals("The app has seen the text there", new, seen[name])
            return
        }
        assertSafeOnPhone()
        if (result is SaveResult.ReplaceInterrupted) {
            val copy = result.copyPath?.name
            if (copy == null) {
                assertNotEquals("The app says nothing about the copy", new, copyName?.let { files()[it] })
            } else {
                assertTrue("The app knows that this is wrong: ${result.message}", copy !in missing)
                if (isAlone) assertEquals(result.message, new, files()[copy])
            }
        } else if (isAlone) {
            assertTrue("The file is missing, but the user only hears $result ${attempt.error}", name in files())
        }
    }

    // What goes wrong

    /** Whether the last fault has found its request. */
    var hasStruck = false
        private set

    /** @property result null if the app was killed, if there was nothing to do, or if the call failed with [error] */
    class Attempt(val result: SaveResult?, val error: ServerError? = null)

    suspend fun attempt(call: suspend ReplaceTrial.() -> SaveResult?): Attempt = unheard(call).also(::hear)

    private suspend fun unheard(call: suspend ReplaceTrial.() -> SaveResult?): Attempt {
        next = 0
        return try {
            Attempt(call())
        } catch (e: ServerException) {
            Attempt(null, e.error)
        } catch (_: CancellationException) {
            // Only the app was cancelled, and not this test.
            currentCoroutineContext().ensureActive()
            Attempt(null)
        }
    }

    private fun hear(attempt: Attempt) {
        (attempt.result as? SaveResult.Saved)?.let(::checkNames)
    }

    /**
     * Runs [strike] at [point] of [call]. The app gets what it returns as the answer, or the usual one if this is null.
     *
     * @return null if the call has no such request
     */
    suspend fun strikeAt(
        point: Point,
        call: suspend ReplaceTrial.() -> SaveResult?,
        strike: () -> MockResponse?,
    ): Attempt? {
        hasStruck = false
        fault = Fault(point, strike)
        val attempt = attempt(call)
        hasStruck = fault == null
        fault = null
        return attempt.takeIf { hasStruck }
    }

    /** From [point] of [call] on, [times] requests or their answers are lost, or fewer if the app reconnects. */
    suspend fun loseAt(point: Point, times: Int, call: suspend ReplaceTrial.() -> SaveResult?): Attempt? =
        strikeAt(point, call) {
            losses = times - 1
            lostAnswer()
        }

    fun reconnect() {
        losses = 0
    }

    /**
     * Kills the app at [point] of [call], and starts it again.
     *
     * @param last happens on the server just before
     * @return false if the call has no such request
     */
    suspend fun killAt(point: Point, last: () -> Unit = {}, call: suspend ReplaceTrial.() -> SaveResult?): Boolean {
        var draftWhenKilled: ByteArray? = null
        var requestsWhenKilled = 0
        var isStrict = false
        strikeAt(point, call) {
            last()
            // From now on, nothing reaches the server, neither from OkHttp nor from a cleanup.
            losses = Int.MAX_VALUE
            draftWhenKilled = draftFile.readBytes()
            requestsWhenKilled = server.log.size
            isStrict = isAlone && isReplacing
            app.close()
            lostAnswer()
        } ?: return false
        restart(requireNotNull(draftWhenKilled), isStrict)
        assertEquals("A dead app sends nothing", requestsWhenKilled, server.log.size)
        return true
    }

    /**
     * Kills the app right after it has changed the draft for the [write]th time in [call], counted from 0, and starts
     * it again. No request has to lie between two changes, so [killAt] cannot strike there. After the last change, the
     * result is ready, but nobody hears of it any more.
     *
     * @return false if the call changes the draft less often
     */
    suspend fun killAfterWrite(write: Int, call: suspend ReplaceTrial.() -> SaveResult?): Boolean {
        // The store lets everybody in one after the other, in the order in which they have come. So whoever joins the
        // queue again before leaving is inside after every single change.
        val field = DraftStore::class.java.getDeclaredField("access").apply { isAccessible = true }
        val store = field.get(app.drafts) as Mutex
        val isOver = AtomicBoolean()
        val draftWhenKilled = AtomicReference<ByteArray>()
        store.lock()
        var draft = draftFile.readBytes()
        val attempt = coroutineScope {
            val watch = launch(Dispatchers.Default) {
                var writes = 0
                do {
                    // The last change can be the end of the call, so this looks once more after that.
                    val isLastLook = isOver.get()
                    val now = draftFile.readBytes()
                    if (!now.contentEquals(draft) && writes++ == write) {
                        losses = Int.MAX_VALUE
                        draftWhenKilled.set(now)
                        app.close()
                    }
                    draft = now
                    val again = launch(start = CoroutineStart.UNDISPATCHED) { store.lock() }
                    store.unlock()
                    again.join()
                } while (!isLastLook && draftWhenKilled.get() == null)
                store.unlock()
            }
            unheard(call).also {
                isOver.set(true)
                watch.join()
            }
        }
        hasStruck = draftWhenKilled.get() != null
        if (hasStruck) restart(draftWhenKilled.get(), isStrict = false) else hear(attempt)
        return hasStruck
    }

    private suspend fun restart(draftWhenKilled: ByteArray, isStrict: Boolean) {
        app.awaitClosed()
        server.awaitIdle()
        assertArrayEquals("A dead app writes nothing", draftWhenKilled, draftFile.readBytes())
        checkState("when it was killed", files(), draft(), isStrict)
        app = SaveSetup(phone)
        seen.clear()
        missing.clear()
        reconnect()
    }

    /**
     * The upload that the server has just stored has lost its end, because the disk is full.
     *
     * @return false if the last request was no upload
     */
    fun cutOffUpload(): Boolean {
        val action = server.log.last()
        if (!action.startsWith("upload ")) return false
        server.change(action.removePrefix("upload "), new.dropLast(1))
        return true
    }

    /** From now on, the phone cannot store the draft. */
    fun fillPhone() = check(draftBlocker.resolve("x").mkdirs())

    fun freePhone() = check(draftBlocker.deleteRecursively())

    private val draftFile get() = phone.resolve("drafts/$draftId/draft.json")
    private val draftBlocker get() = draftFile.resolveSibling("draft.json.tmp")

    // Other people

    /**
     * Somebody else stores [content] as the file, or as its copy if [isCopy]. Null stands for deleting it.
     *
     * @param isTheirs whether the app must not destroy it. A copy that was cut off looks like one that the app has to
     *   remove.
     */
    fun meddle(content: String?, isCopy: Boolean = false, isTheirs: Boolean = true) {
        val file = if (isCopy) copyName else name
        // Nobody can guess the name of the copy before it is there.
        if (file == null || (isCopy && file !in files())) return
        reduction = if (content == null) Theirs(null, served, striking) else null
        disturb { server.change(file, content) }
        if (content != null && isTheirs) theirs[file] = Theirs(content, served, striking) else theirs -= file
    }

    /** Somebody else has replaced the file by a folder, or its copy if [isCopy]. */
    fun meddleWithFolder(isCopy: Boolean = false) {
        val file = if (isCopy) copyName else name
        if (file == null || (isCopy && file !in files())) return
        reduction = Theirs(null, served, striking)
        disturb { server.changeToFolder(file) }
        theirs -= file
        theirFolder = file to Theirs(null, served, striking)
    }

    /**
     * A tool that saves space replaces one of two equal files by a link to the other.
     *
     * @param isCopyTheLink otherwise the file becomes the link
     */
    fun linkEqualFiles(isCopyTheLink: Boolean) {
        val copy = copyName ?: return
        if (files()[copy] == null || files()[copy] != files()[name]) return
        disturb { if (isCopyTheLink) server.changeToLink(copy, name) else server.changeToLink(name, copy) }
        reduction = Theirs(new, served, striking)
        linked += copy
    }

    /** Somebody moves the file away, and leaves a link to it. */
    fun moveFileAndLink() {
        val content = files()[name] ?: return
        disturb {
            server.change(MOVED, content)
            server.changeToLink(name, MOVED)
        }
        theirs[MOVED] = Theirs(content, served, striking, isBehindLink = true)
    }

    /** From now on, the server shows another folder at the same address. It is empty. */
    fun showAnotherFolder() {
        rightFolder = files()
        disturb { files().keys.forEach { server.change(it, null) } }
    }

    fun showRightFolder() {
        files().keys.forEach { server.change(it, null) }
        rightFolder?.forEach(server::change)
        rightFolder = null
    }

    /** Somebody or something else changes the folder. From now on, the trial checks only what must hold anyway. */
    fun disturb(change: () -> Unit) {
        isAlone = false
        change()
    }

    // The requests

    private class Fault(val point: Point, val strike: () -> MockResponse?)

    /**
     * What somebody else has done.
     *
     * @property content what the file holds since then, or null if it was deleted
     * @property request the number of the current request at that time
     * @property moment null if the app was not running
     * @property isBehindLink whether the app reaches it only through a link
     */
    private class Theirs(val content: String?, val request: Int, val moment: Moment?, val isBehindLink: Boolean = false)

    @Volatile private var fault: Fault? = null
    @Volatile private var strikingAnswer: MockResponse? = null
    @Volatile private var striking: Moment? = null

    /** The number of the next request in this call, of the current one in this call, and of the current one at all. */
    @Volatile private var next = 0
    @Volatile private var current = 0
    @Volatile private var served = 0

    /** How many of the next requests are lost, whether the current one is, and whether the app got its last answer. */
    @Volatile private var losses = 0
    @Volatile private var isLost = false
    @Volatile private var isAnswered = true

    @Volatile private var filesBefore = emptyMap<String, String>()
    @Volatile private var actionBefore = ""

    /** What the app has last read in each file. There is nothing here if it has to look again. */
    private val seen = ConcurrentHashMap<String, String>()
    @Volatile private var hasSeenNew = false

    /** The files that the app has not found when it last asked for them or for a list. */
    private val missing: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Whether the app knows that somebody else has deleted the file. */
    @Volatile private var hasSeenDeleted = false

    /** What the draft must hold. */
    @Volatile private var typed = new

    /** What the user has agreed to save, and what was there before. */
    private val complete: MutableSet<String> = Collections.synchronizedSet(mutableSetOf(old, new))

    /** The files that the user has asked for, and all files that uploads of the app have created. */
    private val targets: MutableSet<String> = Collections.synchronizedSet(mutableSetOf(name))
    private val made: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    /** Whether a delete of the app has left no complete file. Then the app may repair that at any time. */
    @Volatile private var hasDestroyedText = false

    /** If true, every request belongs to the guarded replace. */
    @Volatile private var isReplacing = false

    /** If false, somebody else has changed something. */
    @Volatile private var isAlone = true

    /** What somebody else has stored, by its name. */
    private val theirs = ConcurrentHashMap<String, Theirs>()
    @Volatile private var theirFolder: Pair<String, Theirs>? = null

    /** Whether it was there before the current request. */
    @Volatile private var hadTheirFolder = false

    /** Copies that are the same file as the target. If the user deletes one, both are gone. */
    private val linked: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    /** Somebody else has left only one file with the text, because they have deleted the other or made it a link. */
    @Volatile private var reduction: Theirs? = null

    /** What the right folder holds while the server shows another one. */
    @Volatile private var rightFolder: Map<String, String>? = null

    private suspend fun <T> onlyReplacing(call: suspend () -> T): T {
        isReplacing = true
        return try {
            call()
        } finally {
            isReplacing = false
        }
    }

    private fun beforeActing(action: String) {
        strikingAnswer = null
        isLost = losses > 0
        if (isLost) {
            losses--
            isAnswered = false
            return
        }
        current = next++
        served++
        val files = files()
        val draft = runBlocking { draft() }
        checkState("before $action", files, draft, isStrict = isAlone && isReplacing)
        checkRequest(action, files, draft?.journal)
        strikingAnswer = strikeIf(Moment.BEFORE)
        filesBefore = files()
        hadTheirFolder = theirFolder?.let { server.hasFolder(it.first) } == true
    }

    private fun afterActing(action: String, response: MockResponse): MockResponse {
        val files = files()
        val draft = runBlocking { draft() }
        checkState("after $action", files, draft, isStrict = isAlone && isReplacing)
        checkEffect(action, files)
        actionBefore = action
        if (action.startsWith("upload ")) made += files.keys - filesBefore.keys
        val asked = if (action == "list") made + targets else setOf(action.substringAfter(' '))
        // After its own changes, the app has to look again, even if the answer is lost.
        if (action.isChange()) {
            seen -= asked
            missing -= asked
        }
        val answer = strikeIf(Moment.AFTER)
        isAnswered = answer == null
        if (answer != null) return answer
        if (action.isChange()) return response
        missing -= asked
        missing += asked - files.keys
        // A list tells which files are there, and a check whether a file is still the same, but not what they hold.
        if (action.startsWith("check ")) seen -= asked.filter { seen[it] != files[it] }.toSet()
        if (action.startsWith("read ")) {
            seen -= asked
            asked.forEach { file -> files[file]?.let { seen[file] = it } }
        }
        hasSeenNew = hasSeenNew || seen[name] == new
        if (action == "read $name") {
            // Before step 3, it cannot be this replace that has deleted the file.
            val step = draft?.journal?.takeIf { it.target == target && it.originalSha256 != null }?.step
            val isBeforeStepThree = step == SaveStep.UPLOAD_COPY || step == SaveStep.CHECK_ORIGINAL
            hasSeenDeleted = name in missing && (hasSeenDeleted || isBeforeStepThree)
        }
        return response
    }

    private fun strikeIf(moment: Moment): MockResponse? {
        val fault = fault?.takeIf { it.point == Point(current, moment) } ?: return null
        this.fault = null
        striking = moment
        return fault.strike().also { striking = null }
    }

    /**
     * What holds at every moment (`INV-13`).
     *
     * @param isStrict if only the guarded replace has touched the folder
     */
    private fun checkState(moment: String, files: Map<String, String>, draft: Draft?, isStrict: Boolean) {
        fun require(holds: Boolean, problem: () -> String) {
            if (!holds) problems += "$moment: ${problem()}"
        }
        if (rightFolder != null) return
        require(others.all { files[it.key] == it.value }) { "somebody else's files have changed: $files" }
        val save = draft?.journal
        val copy = save?.copy?.name
        // Everything that the user or the draft can still find.
        val paths = draft?.leftovers.orEmpty() + listOfNotNull(draft?.unfinishedReplace?.copy, draft?.activeSave?.copy)
        val known = targets + leftovers + paths.map { it.segments.last() }
        val isComplete = !isAlone || known.any { files[it] in complete }
        require(isComplete) { "the server has neither the original nor the new text: $files" }
        if (!isStrict) return

        require(draft?.document?.text == typed) { "the text is not on the phone" }
        val isKnown = save?.target == target && save.sha256 == hash(new) && save.originalSha256 == hash(old)
        require(isKnown) { "the draft does not know what is going on: $save" }
        val renamed = question.copy?.name
        val hasRightName = if (renamed == null) copy?.matches(temporaryName) == true else copy == renamed
        require(hasRightName) { "the copy has the wrong name: $copy" }
        val unknown = files.keys - others.keys - name - setOfNotNull(copy)
        require(unknown.isEmpty()) { "the draft does not know about $unknown" }
    }

    /** What the app may ask for (`INV-12`). */
    private fun checkRequest(action: String, files: Map<String, String>, save: ActiveSave?) {
        fun require(holds: Boolean, problem: String) {
            if (!holds) problems += "$action: $problem"
        }
        if (rightFolder != null) return require(!isReplacing || !action.isChange(), "this is not the right folder")
        val file = save?.target?.name
        val copy = save?.copy?.name
        val canBeMissing = save != null && save.step >= SaveStep.DELETE_ORIGINAL
        if (action == "delete $file" || (action == "upload $file" && isReplacing)) {
            require(canBeMissing, "the draft does not know yet that the file will be missing")
            val isOver = save?.step == SaveStep.DELETE_COPY && !hasDestroyedText
            require(!isOver, "the text was in its place, so what has happened since is theirs")
        }
        if (action == "upload $file" && isReplacing) {
            require(!hasSeenDeleted, "somebody has deleted the file, and the user did not agree to create it again")
        }
        when {
            action == "delete $file" -> {
                val isSafe = copy != null && copy !in missing && hash(seen[copy]) == save.sha256
                require(isSafe, "the app knows no complete copy")
                val isAgreed = file !in files || hash(files[file]) == save?.originalSha256
                require(!isAlone || isAgreed, "the user did not agree to this")
            }
            action == "delete $copy" -> {
                // Before step 3, any other content is somebody else's complete file. But the file has to be there.
                val isLast = file in missing || (canBeMissing && seen[file] !in complete)
                val isNeeded = isLast && !hasSeenNew && hash(files[copy]) == save?.sha256
                require(!isNeeded, "the app knows no other complete file on the server")
            }
            action.startsWith("delete ") -> require(false, "this file is not a part of the replace")
            action == "upload $file" && isReplacing && isAlone -> require(file !in files, "the file is still there")
        }
    }

    /** What the server has really done. */
    private fun checkEffect(action: String, files: Map<String, String>) {
        for ((file, change) in theirs) {
            if (filesBefore[file] != change.content || files[file] == change.content) continue
            // Nobody can close this gap: the request was on its way, or the app sent it as soon as it had looked.
            val hasLooked = actionBefore == "read $file" ||
                (action == "upload $file" && (actionBefore == "delete $file" || actionBefore == "list"))
            val isInstant = if (change.isBehindLink) change.isTooLateToSee() else change.isWithin(1) && hasLooked
            val isOnItsWay = change.moment == Moment.BEFORE && served == change.request
            if (!isInstant && !isOnItsWay) problems += "$action has destroyed what somebody else had stored as $file"
        }
        theirFolder?.let { (folder, change) ->
            // miniserve deletes a folder with everything in it.
            val isDeleted = hadTheirFolder && !server.hasFolder(folder)
            if (isDeleted && !change.isTooLateToSee()) problems += "$action has deleted somebody else's folder"
        }
        val own = made + name
        val isLoss = own.any { filesBefore[it] in complete } && own.none { files[it] in complete }
        hasDestroyedText = hasDestroyedText || (isLoss && action.startsWith("delete "))
        // Once the text was in its place, it is their decision to delete it.
        val reduction = reduction?.takeUnless { it.content == null && hasSeenNew }
        if (isLoss && reduction != null && !reduction.isTooLateToSee()) {
            problems += "$action has destroyed the last complete file"
        }
        if (!isAlone || !isReplacing) return
        val asked = action.substringAfter(' ').takeIf { action.isChange() }
        val changed = (filesBefore.keys + files.keys).filter { filesBefore[it] != files[it] }
        if ((changed - setOfNotNull(asked)).isNotEmpty()) problems += "$action has changed $changed"
    }

    /** After a save, the app names exactly those of its copies that are still there. */
    private fun checkNames(saved: SaveResult.Saved) {
        val files = files().keys
        val told = saved.leftovers.map { it.segments.last() }
        leftovers += told
        if (told.distinct() != told) problems += "the app names a file twice: $told"
        told.filter { it in linked }.forEach { problems += "the user must not delete $it, but the app calls it a copy" }
        if (rightFolder != null) return
        (told - made).forEach { problems += "the app names $it, but has not made it" }
        // Without an answer to its last request, the app cannot know.
        if (isAnswered && isAlone) (told - files).forEach { problems += "the app names $it, but it is gone" }
        val untold = made.filter(::isCopy) - leftovers - targets
        if (untold.isNotEmpty()) problems += "the app has forgotten $untold"
    }

    private fun String.isChange() = startsWith("delete ") || startsWith("upload ")

    /** Whether the current request is at most the [count]th one since then. */
    private fun Theirs.isWithin(count: Int): Boolean = moment != null && served - request < count + moment.ordinal

    /** The list shows a link, but only the file shows its content. So one of the two looks is older than the other. */
    private fun Theirs.isTooLateToSee(): Boolean = isWithin(2)

    private val hashes = ConcurrentHashMap<String, String>()

    /** Null if there is no such file. */
    private fun hash(text: String?): String? = text?.let { hashes.getOrPut(it) { sha256Of(it.toByteArray()) } }

    private companion object {
        const val MOVED = "moved.md"

        /** Somebody else's file has this name, apart from its extension. */
        const val OTHER_NAME = "00000000-0000-4000-8000-000000000000"

        /** What common file systems allow, in bytes. */
        const val LONGEST_NAME = 255
    }
}
