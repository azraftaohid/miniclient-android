package me.azraftaohid.miniclient.editing

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.editing.FakeMiniserve.Duplicates
import me.azraftaohid.miniclient.editing.Moment.AFTER
import me.azraftaohid.miniclient.editing.Moment.BEFORE
import me.azraftaohid.miniclient.protocol.address
import mockwebserver3.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Strikes at every request of a guarded replace and of its recovery: kills, lost answers, broken connections, full
 * disks, and other people (`EDIT-01`, `INV-12`, `INV-13`). No request is listed here, because [forEveryPoint] finds
 * them all, and [ReplaceTrial] checks both invariants before and after each of them.
 *
 * Thousands of trials take their time, so none is repeated without need. Two kills that leave the same files and the
 * same draft are followed up only once, see [Lab.killedStates]. As long as nobody else interferes, no upload meets an
 * existing file, which [ReplaceTrial] checks too, so the server's setting for duplicates makes no difference.
 *
 * `GuardedReplaceContractTest` repeats the kills with the real servers.
 */
class GuardedReplaceFaultTest {

    @get:Rule
    val phones = folderInMemory()

    private data class Case(
        val entry: Entry,
        val duplicates: Duplicates,
        val name: String,
        val old: String = "old",
        val new: String = "new",
    )

    private val names = listOf("notes.md", "Makefile", ".gitignore")

    private val allCases = Entry.entries.flatMap { entry ->
        Duplicates.entries.flatMap { duplicates -> names.map { Case(entry, duplicates, it) } }
    }

    /** Every setting with every entry, and each name twice. */
    private val someCases = Entry.entries.flatMap { entry ->
        Duplicates.entries.map { Case(entry, it, names[(it.ordinal + entry.ordinal) % names.size]) }
    }

    /** For what does not depend on the setting. */
    private val twoCases = listOf(
        Case(Entry.TEMPORARY_NAME, Duplicates.ERROR, "notes.md"),
        Case(Entry.RENAMED_COPY, Duplicates.RENAME, "Makefile"),
    )

    /** Names that need escapes, and texts that are empty or have not changed. */
    private val specialCases = listOf(
        Case(Entry.TEMPORARY_NAME, Duplicates.ERROR, "a  \"b\" 100% #1.md"),
        Case(Entry.RENAMED_COPY, Duplicates.RENAME, "a  \"b\" 100% #1.md"),
        Case(Entry.TEMPORARY_NAME, Duplicates.ERROR, "empty.md", new = ""),
        Case(Entry.RENAMED_COPY, Duplicates.RENAME, "empty.md", new = ""),
        Case(Entry.TEMPORARY_NAME, Duplicates.ERROR, "was-empty.md", old = ""),
        Case(Entry.TEMPORARY_NAME, Duplicates.ERROR, "unchanged.md", new = "old"),
    )

    private val trials = AtomicInteger()
    private val failures: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** One server for all trials of a [case]. */
    private inner class Lab(val case: Case) : AutoCloseable {
        val nas = FakeMiniserve()
        private val web = quickWebServer(nas).apply { start() }

        private var failed = 0

        /**
         * Runs [block] at the point where the user agrees to the replace, with a new phone and new files. A failure
         * does not stop the other trials, unless there are too many.
         *
         * @return false if the call has no such request
         */
        suspend fun trial(what: Any, block: suspend ReplaceTrial.() -> Boolean): Boolean {
            // Otherwise the web server would keep every request of all trials.
            while (web.takeRequest(0, TimeUnit.SECONDS) != null) continue
            nas.clear()
            nas.canUpload = true
            nas.canDelete = true
            nas.duplicates = if (case.entry == Entry.RENAMED_COPY) Duplicates.RENAME else case.duplicates
            val phone = synchronized(phones) { phones.newFolder() }
            val trial = ReplaceTrial(nas, web.address(), RemotePath.ROOT, phone, case.name, case.old, case.new)
            trials.incrementAndGet()
            return try {
                trial.open(case.entry)
                // The server can have been started again with another setting.
                nas.duplicates = case.duplicates
                trial.block().also { assertEquals(emptyList<String>(), trial.problems) }
            } catch (e: CancellationException) {
                // The test takes too long.
                throw e
            } catch (e: Throwable) {
                failures += "$case, $what: $e\n    $trial"
                if (++failed == 20) throw AssertionError("Too many failures")
                trial.hasStruck
            } finally {
                trial.close()
                phone.deleteRecursively()
            }
        }

        /** A kill for every different state in which a kill during the replace can leave the phone and the server. */
        suspend fun killedStates(): List<Point> = killedStates.getOrPut(case) {
            val states = mutableMapOf<Any, Point>()
            forEveryPoint { point ->
                trial(point) {
                    if (!killAt(point) { replace() }) return@trial noMoreRequests()
                    states.putIfAbsent(state(), point)
                    true
                }
            }
            states.values.toList()
        }

        /** What the app asks for if nothing goes wrong. */
        suspend fun requests(): List<String> = undisturbed.getOrPut(case) {
            var requests = emptyList<String>()
            trial("no fault") {
                replace()
                requests = log
                true
            }
            requests
        }

        /** Reports a failure instead of stopping the other cases. */
        suspend fun runAll(block: suspend Lab.() -> Unit) = try {
            block()
        } catch (e: AssertionError) {
            failures += "$case: $e"
        }

        override fun close() = web.close()
    }

    /** Runs [block] for all [cases], several at a time, and reports all failures together. */
    private fun inEvery(cases: List<Case>, block: suspend Lab.() -> Unit) = runBlocking(Dispatchers.IO) {
        val slots = Semaphore(Runtime.getRuntime().availableProcessors())
        withTimeout(180_000) {
            cases.map { case -> launch { slots.withPermit { Lab(case).use { it.runAll(block) } } } }.joinAll()
        }
        if (failures.isNotEmpty()) {
            throw AssertionError("${failures.size} of $trials trials failed:\n" + failures.take(12).joinToString("\n"))
        }
    }

    private suspend fun ReplaceTrial.assertRecovers(): Boolean {
        val result = recover()
        assertTrue("$result", result is SaveResult.Saved && result.leftovers.isEmpty())
        assertFinished()
        return true
    }

    /** The fault has found no request to strike at, so nothing went wrong. */
    private suspend fun ReplaceTrial.noMoreRequests(): Boolean {
        assertFinished()
        return false
    }

    private suspend fun ReplaceTrial.assertKilledAt(point: Point) = assertTrue(killAt(point) { replace() })

    @Test
    fun `a kill at any request loses nothing, and a recovery finishes the replace`() =
        inEvery(allCases + specialCases) {
            forEveryPoint { point ->
                trial(point) { if (killAt(point) { replace() }) assertRecovers() else noMoreRequests() }
            }
        }

    @Test
    fun `a second kill at any request of the recovery loses nothing either`() = inEvery(twoCases) {
        for (first in killedStates()) forEveryPoint { second ->
            trial("$first, then $second") {
                assertKilledAt(first)
                if (killAt(second) { recover() }) assertRecovers() else noMoreRequests()
            }
        }
    }

    @Test
    fun `after a kill, any other save loses nothing either`() = inEvery(someCases) {
        for (point in killedStates()) {
            for (text in listOf("new", "newer")) trial("$point, then '$text'") {
                assertKilledAt(point)
                type(text)
                agreeUntilSaved(text = text)
                assertFinished(text)
                assertEquals(emptySet<String>(), leftovers)
                true
            }
            trial("$point, then Save As") {
                assertKilledAt(point)
                assertTrue(saveAs("c.txt") is SaveResult.Saved)
                assertEquals("new", files()["c.txt"])
                assertTrue("The original, or the finished replace", files()[name] in listOf("old", "new"))
                assertNothingUntold()
                assertEquals(emptySet<String>(), leftovers)
                true
            }
        }
    }

    /** The replace saves the text that the user has agreed to, and the newer one stays in the draft. */
    @Test
    fun `typing on during a replace or after a kill loses nothing`() = inEvery(someCases) {
        forEveryGap { point ->
            trial("typing at $point") {
                val attempt = strikeAt(point, { replace() }) {
                    runBlocking { type("newer") }
                    null
                } ?: return@trial noMoreRequests()
                assertHonest(attempt)
                assertEquals("new", files()[name])
                assertTypedOn()
            }
        }
        for (point in killedStates()) trial("typing after a kill at $point") {
            assertKilledAt(point)
            type("newer")
            // If only the phone had the older text, nobody has it any more, and the app has to ask again.
            val expected = if (recover() is SaveResult.Saved) "new" else "old"
            assertEquals(expected, files()[name])
            assertTypedOn()
        }
    }

    private suspend fun ReplaceTrial.assertTypedOn(): Boolean {
        assertSafeOnPhone()
        assertTrue(requireNotNull(draft()).isDirty)
        agreeUntilSaved(text = "newer")
        assertFinished("newer")
        assertEquals(emptySet<String>(), leftovers)
        return true
    }

    @Test
    fun `lost requests and answers change nothing in the end`() = inEvery(someCases) {
        // OkHttp sends some requests again by itself. The last number stands for a connection that stays broken.
        for (times in listOf(1, 2, 3, Int.MAX_VALUE)) for (isRecovery in listOf(true, false)) {
            // What follows a recovery does not depend on the setting either.
            if (isRecovery && case !in someCases.take(1) + someCases.takeLast(1)) continue
            forEveryPoint { point ->
                trial("$times lost from $point, recovery $isRecovery") {
                    val attempt = loseAt(point, times) { replace() } ?: return@trial noMoreRequests()
                    assertHonest(attempt)
                    reconnect()
                    if (!isRecovery) {
                        agreeUntilSaved()
                        assertFinished()
                    } else if (attempt.error != null && draft()?.unfinishedReplace == null) {
                        assertStopped()
                    } else {
                        recover()
                        assertFinished()
                    }
                    true
                }
            }
        }
    }

    @Test
    fun `an upload that a full disk cuts off is never taken for the text`() = inEvery(someCases) {
        val uploads = requests().indices.filter { requests()[it].startsWith("upload ") }.map { Point(it, AFTER) }
        for (end in listOf("error", "lost answer", "success", "kill")) for (point in uploads) trial("$end at $point") {
            if (end == "kill") {
                assertTrue(killAt(point, last = { cutOffUpload() }) { replace() })
            } else {
                val attempt = strikeAt(point, { replace() }) {
                    assertTrue(cutOffUpload())
                    when (end) {
                        "error" -> MockResponse(code = 500)
                        "lost answer" -> lostAnswer()
                        // Reading the file again is the only way to notice this.
                        else -> null
                    }
                }
                assertHonest(requireNotNull(attempt))
            }
            agreeUntilSaved(recover())
            assertFinished()
            assertEquals(emptySet<String>(), leftovers)
            true
        }
    }

    @Test
    fun `a phone that is full from any request on costs nothing`() = inEvery(twoCases) {
        forEveryPoint { point ->
            trial(point) {
                val attempt = strikeAt(point, { replace() }) {
                    fillPhone()
                    null
                } ?: return@trial noMoreRequests()
                assertHonest(attempt)
                freePhone()
                assertRecovers()
            }
        }
    }

    // Other people

    /** What somebody else does to the file, and to its copy if there is a second value. Null stands for deleting it. */
    private val meddlings = listOf(
        listOf("theirs"), listOf(""), listOf(null), listOf("theirs", null), listOf(null, "theirs"), listOf(null, null),
    )

    private fun ReplaceTrial.meddle(changes: List<String?>) {
        if (changes.size > 1) meddle(changes[1], isCopy = true, isTheirs = false)
        meddle(changes[0])
    }

    /** Whatever has happened: the app knows the truth, and the user can still save the text. */
    private suspend fun ReplaceTrial.assertCanGoOn(attempt: ReplaceTrial.Attempt): Boolean {
        assertHonest(attempt)
        if (attempt.result !is SaveResult.Saved) {
            val saved = agreeUntilSaved(attempt.result)
            assertEquals("new", files()[saved.draft.path.name])
        }
        return true
    }

    /** Lets somebody else [act] at every request, and after a kill at every request, before the app starts again. */
    private suspend fun Lab.disturbEverywhere(what: Any, act: ReplaceTrial.() -> Unit) {
        forEveryGap { point ->
            trial("$what at $point") {
                val attempt = strikeAt(point, { replace() }) {
                    act()
                    null
                }
                if (attempt != null) assertCanGoOn(attempt) else noMoreRequests()
            }
        }
        for (point in killedStates()) trial("$what after a kill at $point") {
            assertKilledAt(point)
            act()
            assertCanGoOn(attempt { recover() })
        }
    }

    @Test
    fun `what somebody else does to the file at any request is never undone`() = inEvery(someCases) {
        for (changes in meddlings) disturbEverywhere(changes) { meddle(changes) }
    }

    /** A file that vanishes can also be a delete from before the kill that arrives late. */
    @Test
    fun `what somebody else does to the file at any request of the recovery is never undone`() =
        inEvery(twoCases + Case(Entry.TEMPORARY_NAME, Duplicates.OVERWRITE, "notes.md")) {
            for (change in listOf("theirs", null)) for (first in killedStates()) forEveryGap { second ->
                trial("$change at $second of the recovery from $first") {
                    assertKilledAt(first)
                    val attempt = strikeAt(second, { recover() }) {
                        meddle(change)
                        null
                    }
                    if (attempt != null) assertCanGoOn(attempt) else noMoreRequests()
                }
            }
        }

    /**
     * The delete was on its way when the app was killed, and the server is slow. So the file can still vanish during
     * the recovery, and the app must not have forgotten why.
     */
    @Test
    fun `a delete that arrives late needs no question`() = inEvery(twoCases) {
        val first = Point(requests().indexOf("delete ${case.name}"), BEFORE)
        forEveryGap { second ->
            trial("late at $second of the recovery") {
                assertKilledAt(first)
                if (!killAt(second, last = { meddle(null) }) { recover() }) return@trial noMoreRequests()
                // Once the text was in its place, only the user can know who has deleted it.
                val isUnclear = draft()?.unfinishedReplace?.step == SaveStep.DELETE_COPY
                if (isUnclear) assertCanGoOn(attempt { recover() }) else assertRecovers()
            }
        }
    }

    /** As long as the text is not in its place, the app must not give up the only complete file. */
    @Test
    fun `a file that vanishes while another save gives up the replace leaves its copy`() = inEvery(twoCases) {
        for (first in killedStates()) for (isFolder in listOf(false, true)) forEveryGap { second ->
            trial("gone at $second of a Save As after a kill at $first, now a folder $isFolder") {
                assertKilledAt(first)
                val attempt = strikeAt(second, { saveAs("c.txt") }) {
                    if (isFolder) meddleWithFolder() else meddle(null)
                    null
                } ?: return@trial false
                agreeUntilSaved(attempt.result)
                assertNothingUntold()
                true
            }
        }
    }

    /** Somebody has cleaned up, and then the connection breaks during the recovery. */
    @Test
    fun `the app does not call a text safe in a copy that it has seen missing`() = inEvery(twoCases) {
        for (first in killedStates()) forEveryPoint { second ->
            trial("offline from $second after a kill at $first") {
                assertKilledAt(first)
                meddle(null, isCopy = true)
                val attempt = loseAt(second, Int.MAX_VALUE) { recover() } ?: return@trial false
                assertHonest(attempt)
                true
            }
        }
    }

    @Test
    fun `what somebody else makes of the copy is never deleted`() = inEvery(someCases) {
        disturbEverywhere("theirs in the copy") { meddle("theirs", isCopy = true) }
        // Before the app has seen the whole copy, an empty one looks like an upload that was cut off.
        disturbEverywhere("nothing in the copy") { meddle("", isCopy = true, isTheirs = wasCopyComplete) }
    }

    /** miniserve would delete it with everything in it. */
    @Test
    fun `a folder that has taken the name of the copy is never deleted`() = inEvery(someCases) {
        for (request in requests().indexOf("delete ${case.name}")..requests().lastIndex) {
            val point = Point(request, AFTER)
            trial("a folder at $point") {
                val attempt = strikeAt(point, { replace() }) {
                    meddleWithFolder(isCopy = true)
                    null
                }
                assertCanGoOn(requireNotNull(attempt))
            }
        }
    }

    /** Nobody can read a folder like a file. */
    @Test
    fun `a folder in the place of the copy still leaves a way to save the text`() = inEvery(someCases) {
        for (point in killedStates()) trial("a folder after a kill at $point") {
            assertKilledAt(point)
            meddleWithFolder(isCopy = true)
            val saved = agreeUntilSaved(attempt { recover() }.result)
            assertEquals("new", files()[saved.draft.path.name])
            true
        }
    }

    /** The app asks for a list just before it reads and deletes the original, and this list shows what is missing. */
    @Test
    fun `without its copy, the original is not deleted`() = inEvery(someCases) {
        disturbEverywhere("no copy") { meddle(null, isCopy = true) }
    }

    @Test
    fun `a folder in the place of the file still leaves a way to save the text`() = inEvery(someCases) {
        disturbEverywhere("a folder") { meddleWithFolder() }
    }

    /** Only the option `-l` marks links in the list. Without it, nobody can tell that a file was moved (`B-16`). */
    @Test
    fun `links that somebody else makes at any request cost nothing`() = inEvery(someCases) {
        disturbEverywhere("a file that was moved and links to its new place") { moveFileAndLink() }
        for (isMarked in listOf(true, false)) {
            nas.marksLinks = isMarked
            for (isCopy in listOf(true, false)) {
                disturbEverywhere("a link, marked $isMarked, copy $isCopy") { linkEqualFiles(isCopyTheLink = isCopy) }
            }
        }
    }

    // The server

    /** For example, because it was started again with other options. */
    @Test
    fun `a right that is taken away at any request costs nothing`() = inEvery(someCases) {
        for (right in listOf("upload", "delete")) {
            fun allow(isAllowed: Boolean) {
                if (right == "upload") nas.canUpload = isAllowed else nas.canDelete = isAllowed
            }
            // This list is the last chance to see it.
            val lastList = requests().take(requests().indexOf("delete ${case.name}")).lastIndexOf("list")

            suspend fun ReplaceTrial.assertRestored(attempt: ReplaceTrial.Attempt, isListed: Boolean): Boolean {
                assertHonest(attempt)
                if (isListed) assertTrue("Without the right to $right, the original must stay", name in files())
                allow(true)
                val saved = agreeUntilSaved(attempt.result)
                assertEquals("new", files()[saved.draft.path.name])
                assertNothingUntold()
                return true
            }
            forEveryGap { point ->
                trial("no $right at $point") {
                    val attempt = strikeAt(point, { replace() }) {
                        allow(false)
                        null
                    } ?: return@trial noMoreRequests()
                    assertRestored(attempt, isListed = point.request < lastList || point == Point(lastList, BEFORE))
                }
            }
            for (point in killedStates()) trial("no $right after a kill at $point") {
                assertKilledAt(point)
                val wasThere = name in files()
                allow(false)
                assertRestored(attempt { recover() }, isListed = wasThere)
            }
        }
    }

    /** For example, somebody uses the same address to share something else today. */
    @Test
    fun `another folder at the same address does not make the app forget the replace`() = inEvery(twoCases) {
        for (point in killedStates()) for (isSaving in listOf(false, true)) {
            trial("another folder after a kill at $point, saving $isSaving") {
                assertKilledAt(point)
                showAnotherFolder()
                val attempt = attempt { recover() }
                if (isSaving) attempt { save() }
                assertEquals("Nothing is stored in the wrong folder", emptyMap<String, String>(), files())
                assertTrue("${attempt.result}", attempt.result !is SaveResult.Saved)
                showRightFolder()
                agreeUntilSaved(attempt { recover() }.result)
                assertEquals("new", files()[name])
                assertNothingUntold()
                true
            }
        }
    }

    // What the draft must not forget

    /** Runs [block] for every change of the draft, until it returns false because there are no more. */
    private suspend fun forEveryWrite(block: suspend (Int) -> Boolean) {
        for (write in 0..40) if (!block(write)) return
        throw AssertionError("This never ends")
    }

    @Test
    fun `a kill after any change of the draft loses nothing`() = inEvery(twoCases) {
        forEveryWrite { write ->
            trial("killed after change $write") {
                if (!killAfterWrite(write) { replace() }) return@trial noMoreRequests()
                agreeUntilSaved(attempt { recover() }.result)
                assertFinished()
                true
            }
        }
    }

    /**
     * An unfinished replace has a copy that cannot be deleted. The next save settles the replace first, and is killed.
     * The last change of the draft is the end of that save. If the app dies then, nobody has heard of the copy.
     */
    @Test
    fun `a kill after any change of the draft does not make the app forget a copy`() = inEvery(twoCases) {
        val stepFour = Point(requests().indexOf("upload ${case.name}"), AFTER)
        for (isSaveAs in listOf(true, false)) forEveryWrite { write ->
            trial("killed after change $write, Save As $isSaveAs") {
                assertKilledAt(stepFour)
                refuse("delete $copyName") {
                    val isKilled = killAfterWrite(write) { if (isSaveAs) saveAs("c.txt", "newer") else save("newer") }
                    agreeUntilSaved(text = "newer")
                    assertNothingUntold()
                    isKilled
                }
            }
        }
    }

    /** The server answers [request] with an error while [block] runs, and does nothing. */
    private suspend fun <T> Lab.refuse(request: String, block: suspend () -> T): T {
        val usual = nas.instead
        nas.instead = { action -> usual(action) ?: if (action == request) MockResponse(code = 403) else null }
        return try {
            block()
        } finally {
            nas.instead = usual
        }
    }

    /** For example, a virus scanner takes it away. The server has confirmed the upload, so the connection is fine. */
    @Test
    fun `a server that loses the new file does not keep the user from a Save As`() = inEvery(twoCases) {
        trial("lost after step 4") {
            val usual = nas.answer
            nas.answer = { action, response ->
                usual(action, response).also { if (action == "upload ${case.name}") nas.change(case.name, null) }
            }
            replace()
            val result = attempt { saveAs("c.txt") }.result
            nas.answer = usual
            assertTrue("$result", result is SaveResult.Saved)
            assertNothingUntold()
            true
        }
    }

    /** Then the user tries to save the text somewhere else, and this fails too. */
    @Test
    fun `a Save As that fails does not make the app forget that the file is missing`() = inEvery(twoCases) {
        val upload = Point(requests().indexOf("upload ${case.name}"), BEFORE)
        trial("no uploads from step 4 on") {
            strikeAt(upload, { replace() }) {
                nas.canUpload = false
                null
            }
            assertNotNull("There is no way to save it", attempt { saveAs("c.txt") }.error)
            nas.canUpload = true
            val result = recover()
            assertEquals("The recovery says $result", "new", files()[name])
            true
        }
    }

    /** The page that such a save sees does not tell whether the copies are still there. */
    @Test
    fun `a Save As into another folder names only copies that are left`() = inEvery(twoCases) {
        for (point in killedStates()) for (times in 0..4) {
            trial("$times lost after a kill at $point") {
                assertKilledAt(point)
                val save: suspend ReplaceTrial.() -> SaveResult = { saveAs("c.txt", isElsewhere = true) }
                val attempt = if (times == 0) attempt(save) else loseAt(Point(0, BEFORE), times, save)
                agreeUntilSaved(requireNotNull(attempt).result)
                assertNothingUntold()
                true
            }
        }
    }

    /** The first save has made the copy that a guarded replace could begin with (`B-6`). */
    @Test
    fun `a normal save that is interrupted does not forget its copy`() =
        inEvery(Duplicates.entries.map { Case(Entry.TEMPORARY_NAME, it, "notes.md") }) {
            suspend fun ReplaceTrial.assertGoesOn(attempt: ReplaceTrial.Attempt?): Boolean {
                agreeUntilSaved(attempt?.result)
                assertEquals("new", files()[name])
                assertNothingUntold()
                return true
            }
            forEveryPoint { point ->
                trial("killed at $point") { killAt(point) { save() } && assertGoesOn(null) }
            }
            for (times in listOf(1, Int.MAX_VALUE)) forEveryPoint { point ->
                trial("$times lost from $point") {
                    val attempt = loseAt(point, times) { save() } ?: return@trial false
                    reconnect()
                    assertGoesOn(attempt)
                }
            }
        }

    // Single requests

    /** Runs [block] with the point at which the server receives the first request that asks for [action]. */
    private suspend fun Lab.trialAt(action: String, block: suspend ReplaceTrial.(Point) -> Unit) {
        val request = requests().indexOf(action)
        assertTrue(request >= 0)
        trial(action) {
            block(Point(request, BEFORE))
            true
        }
    }

    /** The first delete has done its work, and only its answer is lost. A second one can hit another file. */
    @Test
    fun `the file is never deleted twice`() = inEvery(someCases) {
        trialAt("delete ${case.name}") { point ->
            val attempt = strikeAt(point.copy(moment = AFTER), { replace() }) {
                meddle("theirs")
                lostAnswer()
            }
            assertCanGoOn(requireNotNull(attempt))
        }
    }

    /**
     * Somebody has created the file again before step 4, so the server stores the text under a third name (`B-6`). The
     * answer to that upload can be lost too.
     */
    @Test
    fun `a copy that the server makes in step 4 does not stay behind unmentioned`() =
        inEvery(someCases.filter { it.duplicates == Duplicates.RENAME }) {
            // The user has agreed to replace the original, also if somebody brings it back.
            disturbEverywhere("the original") { meddle("old", isTheirs = false) }
            for (content in listOf("theirs", "old")) for (isLost in listOf(false, true)) {
                trialAt("upload ${case.name}") { point ->
                    val usual = nas.answer
                    nas.answer = { action, response ->
                        val answer = usual(action, response)
                        if (isLost && action == "upload ${case.name}") lostAnswer() else answer
                    }
                    val attempt = strikeAt(point, { replace() }) {
                        meddle(content, isTheirs = false)
                        null
                    }
                    nas.answer = usual
                    agreeUntilSaved(requireNotNull(attempt).result)
                    assertNothingUntold()
                }
            }
        }

    /** The user has gone on typing between the save that made the copy and the answer to its question. */
    @Test
    fun `a renamed copy of an older text does not stay behind unmentioned`() =
        inEvery(someCases.filter { it.entry == Entry.RENAMED_COPY }) {
            trial("newer text") {
                agreeUntilSaved(question, text = "newer")
                assertNothingUntold()
                true
            }
        }

    /** The copy is kept after step 4 has failed. Then the user saves something else, and not this text to this file. */
    @Test
    fun `a copy that was kept does not stay behind unmentioned`() = inEvery(someCases) {
        for (isSaveAs in listOf(true, false)) trialAt("upload ${case.name}") { point ->
            strikeAt(point.copy(moment = AFTER), { replace() }) {
                disturb { cutOffUpload() }
                MockResponse(code = 500)
            }
            recover()
            agreeUntilSaved(if (isSaveAs) attempt { saveAs("c.txt") }.result else null, text = "newer")
            assertNothingUntold()
        }
    }

    /** The server stores duplicates under other names, and deletes nothing. The user wants to have the file back. */
    @Test
    fun `a deleted file can be created again on a server that deletes nothing`() =
        inEvery(someCases.filter { it.entry == Entry.RENAMED_COPY }) {
            trial("deleted by somebody else") {
                nas.canDelete = false
                meddle(null)
                agreeUntilSaved()
                assertEquals("new", files()[name])
                assertNothingUntold()
                true
            }
        }

    private companion object {
        /** What the tests find out about a case, because they all need it. */
        val killedStates = ConcurrentHashMap<Case, List<Point>>()
        val undisturbed = ConcurrentHashMap<Case, List<String>>()
    }
}
