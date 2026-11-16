Below is a technical review of **`implementation_plan.md`** (`input_file_1.md`) validated against the actual codebase in **`repomix-output.xml`** (`input_file_0.xml`), Jetpack Compose/Android APIs, and `miniserve` protocol semantics.

---

## Executive Verdict

The plan correctly identifies several real bottlenecks in the current codebase (per-request `OkHttpClient` instantiation, double `Jsoup.parse` on directory HTML, unthrottled transfer progress updates, missing directory-load cancellation, and cursor-unaware symbol insertion in the editor).

However, **several proposed strategies introduce serious bugs, rely on false assumptions about `miniserve` and Jetpack Compose, or leave major root-cause flaws unaddressed**:

1. **Editor (`TextFieldValue` in `StateFlow` + custom 350 ms debounced undo)** implements a known Jetpack Compose anti-pattern that causes dropped keystrokes and cursor jumps—while ignoring `BasicTextField(state: TextFieldState)` and `UndoState` already shipped in the project's Compose BOM (`2024.09.00`).
2. **Client-side vs. server-side `?search=`** is built on the false assumption that `miniserve`'s `?search=` is recursive, creating a desynchronized dual-query state machine.
3. **Network & Coil caching** caches multiple `ImageLoader` instances (causing memory bloat and `DiskCache` lock contention) and keys `OkHttpClient` by full `baseUrl` rather than origin/TLS config.
4. **`PdfRenderer` off-main-thread rendering** risks native `SIGSEGV` / `IllegalStateException` crashes if `LaunchedEffect` (`Dispatchers.IO`) races with `DisposableEffect`'s `renderer.close()`.
5. **Upload single-pass SHA-256 & transfer throttling** proposes a physically impossible HTTP header streaming order and a `100 ms + 1%` rule that stalls large/unknown-size transfers.
6. **"Modular coordinators" and "single-source-of-truth navigation"** omit the missing DI/factory wiring, circular refresh dependencies, and process-death restoration failures in `MainActivity` / `NavRoutes`.

---

## 1. Wrong Assumptions & Flawed Strategies in the Plan

### 1.1 Editor: Storing `TextFieldValue` in `StateFlow` + Custom Debounced Undo

* **What the plan proposes**: Replace `content: String` in `EditorUiState` (backed by `MutableStateFlow` and `collectAsStateWithLifecycle()`) with `textFieldValue: TextFieldValue`, plus a 350 ms debounced undo/redo stack.
* **Why it is flawed**:
  * **Async `StateFlow` + `TextFieldValue` breaks IME synchronization**: Android's Compose documentation explicitly warns against driving `TextField` / `BasicTextField(value, onValueChange)` through an asynchronous `Flow` or `StateFlow`. Because `MutableStateFlow` -> `collectAsStateWithLifecycle()` dispatches asynchronously across frame boundaries, fast typing, autocorrect, swipe keyboards, or IME composition (`composition: TextRange?`) receive stale `TextFieldValue` snapshots, triggering `InputMethodManager.updateSelection()` resets—causing **dropped characters, cursor jumping, and broken IME composition**.
  * **Reinvents a built-in Foundation 1.7.0 API**: `gradle/libs.versions.toml` uses `composeBom = "2024.09.00"`, which includes Compose Foundation `1.7.0`. Foundation `1.7.0` stabilized `BasicTextField(state: TextFieldState)` along with built-in **`TextFieldState.undoState`** (`undo()`, `redo()`, `canUndo`, `canRedo`, `clearHistory()`) and cursor-safe mutations via `textFieldState.edit { ... }`. Hand-rolling `TextFieldValue` inside `StateFlow` plus a 350 ms debounced undo stack is both unnecessary and error-prone.
  * **350 ms debounce races**: If a user types a burst and immediately taps **Undo**, **Save**, or **Find/Replace** within 350 ms, any un-flushed debounce timer either loses the last edit from the undo history or pushes an out-of-order snapshot. Saving `String`-only snapshots also loses cursor/selection restoration on Undo.
  * **Ambiguous paired-delimiter behavior**: `EditorScreen.kt` (`SymbolAccessoryBar`, lines 463–498) currently renders separate buttons for `"{"`, `"}"`, `"("`, `")"`, `"["`, `"]"`, `"\""`, and ``"`"``. The plan says *"places the caret inside paired delimiters (e.g., `{}`, `()`, `[]`, `""`, ```` ````) when tapped"* without reconciling the button set—if `"{"` auto-inserts `"{}"` while `"}"` remains a separate button, users get duplicate closing braces unless closing-character overtype or paired-button consolidation is explicitly designed.

### 1.2 Browser: False Assumption That `miniserve`'s `?search=` Is Recursive

* **What the plan proposes**:
  * *"instant client-side filtering of the loaded directory alongside server-side recursive search"*
  * *"Separate `localFilterQuery: String` (instant client-side filtering of `listing.entries`) from `serverSearchQuery: String` (server-side `?search=` query)"*
* **Why it is flawed**:
  * **False protocol assumption**: `miniserve`'s `?search=<keyword>` parameter (PR #1505) is **not recursive**—it performs a simple case-insensitive substring filter over the **current directory only**.
  * **Desynchronized state bug**: `miniserve` renders the entire directory in one HTML response without pagination. Once `listing.entries` is loaded, `localFilterQuery` already has 100% of the entries in memory. If pressing Search then sends `?search=foo` to the server, `listing` gets overwritten with only the matching subset. If the user subsequently edits or backspaces `localFilterQuery` to `"f"` or `""`, `listing.entries` no longer contains the other files unless the app detects the mismatch and triggers *another* network fetch to restore the full directory.
  * **Better strategy**: Keep one `searchQuery` for instant in-memory filtering of `listing.entries` (zero network latency, never discards loaded entries). If `?search=` is supported at all, treat it purely as an optional server refresh/override rather than a "recursive search" mode with split state.

### 1.3 Network & Coil: Caching Multiple `ImageLoader`s and Wrong Cache Key

* **What the plan proposes**: Cache `OkHttpClient` and `ImageLoader` instances in an LRU/map cache in `OkHttpClientFactory` keyed by `(baseUrl, username, password, allowInsecureTls)`, sharing the connection pool via `baseClient.newBuilder()`.
* **Why it is flawed**:
  * **Coil `ImageLoader` duplication & `DiskCache` contention**: In Coil 2 (`coil-compose = "2.7.0"`), each `ImageLoader` instance created via `ImageLoader.Builder(context)` allocates its own in-memory `MemoryCache` (up to ~25% of app heap) and opens Coil's default `DiskCache` directory (`cacheDir/image_cache`). Caching multiple `ImageLoader` instances—or swapping them in `MainViewModel.updateActiveEndpoint` without calling `oldLoader.shutdown()`—causes memory bloat and concurrent `DiskLruCache` journal contention on the same directory. Instead, keep **one** app-wide `ImageLoader` whose `Call.Factory` delegates to the active/pooled `OkHttpClient` (or shut down the old one on swap).
  * **Overly broad `OkHttpClient` cache key (`baseUrl`)**: None of `OkHttpClientFactory`'s configuration (timeouts, SSL, interceptor) depends on URL path. Keying by full `baseUrl` splits client entries if a user connects to `http://host:8080/docs` vs `http://host:8080/photos` or saves profiles with/without trailing slashes. Meanwhile, `baseClient.newBuilder()` sharing `ConnectionPool` and `Dispatcher` works correctly across TLS configs (OkHttp's `Address.equals()` checks `sslSocketFactory` and `hostnameVerifier`), so keying only by `(originHostPort, username, password, allowInsecureTls)`—or better yet, attaching Basic Auth only when `request.url.host == endpointHost && request.url.port == endpointPort`—is much cleaner and **prevents leaking Basic Auth credentials on external redirects** (e.g., `miniserve --file-external-url`).
  * **Stale credentials in memory**: Caching clients keyed by `(username, password)` keeps plaintext passwords inside long-lived interceptor closures even after a profile is edited or deleted unless evicted on profile mutation.
  * **Timeouts too short for archive streaming**: `OkHttpClientFactory.create()` hardcodes `.readTimeout(60, TimeUnit.SECONDS)` for all calls. `miniserve` generates `.zip` and `.tar.gz` directory archives on the fly; large folders can pause longer than 60 seconds before sending bytes, so transfer clients should use longer or call-specific timeouts via `newBuilder()`.

### 1.4 Transfer Queue: Impossible Single-Pass Upload Hashing, Faulty Throttling, & Unfixed Races

* **What the plan proposes**:
  * *"compute upload SHA-256 digests in a single pass where supported or without blocking queued items"*
  * *"Throttle transfer progress state updates (~100 ms / 1% minimum delta)"*
  * *"Progress callbacks sample `SystemClock.elapsedRealtime()`"*
* **Why it is flawed**:
  * **Single-pass SHA-256 is impossible with `X-File-Hash` request headers**: `MiniserveClient.uploadFile` (lines 255–258) sends `X-File-Hash-Function: SHA256` and `X-File-Hash: <hex>` as **HTTP request headers**, which OkHttp must transmit **before** `MultipartBody` streams the file in `RequestBody.writeTo(sink)`. Neither `MultipartBody` nor `miniserve`/Actix supports post-body HTTP trailers for upload hashes. Avoiding a two-pass read requires either dropping `X-File-Hash` or buffering the file in memory/temp storage (unsafe for large uploads). Furthermore, computing SHA-256 *outside* `Semaphore(3)` ("without blocking queued items") means queuing 30 large files would spawn **30 concurrent `ContentResolver` disk-read hash tasks simultaneously**, thrashing I/O before they even enter `ACTIVE`. Hashing inside `transferSemaphore.withPermit` keeps disk I/O bounded to 3 concurrent transfers.
  * **Stall in `100 ms` / `1%` delta throttling**: If implemented as `AND` (`>= 100 ms && >= 1%`), a 1 GB file takes 10 MB per 1%—freezing UI progress for several seconds on mobile networks—and `totalBytes <= 0` streams (such as chunked `.tar.gz` archives) have no `1%` at all. Throttling must trigger on **`>= 100 ms` OR completion** (and reset `bytesPerSecond = 0L` on terminal states, as well as handle OkHttp retries if `writeTo(sink)` is invoked more than once).
  * **`SystemClock.elapsedRealtime()` breaks JVM tests**: Calling `android.os.SystemClock` directly in the transfer manager throws `"Method elapsedRealtime in android.os.SystemClock not mocked"` in pure JUnit tests (`MiniserveProtocolTest.kt`). Use `System.nanoTime()` or Kotlin's `TimeSource.Monotonic` / an injected clock.
  * **Unfixed `cancelTransfer` / `retryTransfer` race in `MainViewModel`**: In `MainViewModel.kt` (lines 924–927, 1029–1041), `retryTransfer(id)` immediately overwrites `activeJobs[id]` and `activeCalls[id]`, while the old cancelled job's `finally` block executes `activeCalls.remove(id); activeJobs.remove(id)`—**wiping out the new retry job's handle**—and its `catch (CancellationException)` overwrites the new transfer's status back to `CANCELLED`. Two-argument `ConcurrentHashMap.remove(id, job)` / `remove(id, call)` is required.
  * **Premature `MediaStore` pending entries**: `DownloadSaver.prepareDownloadTarget` currently inserts a `MediaStore.Downloads` row (`IS_PENDING = 1`) *before* downloading begins. With `Semaphore(3)`, `prepareDownloadTarget` must execute **inside** `withPermit`, not before it, so queued downloads don't create empty orphan files in `Downloads`.
  * **Upload cancellation lag**: Unlike `downloadToStream`, `MiniserveClient.uploadFile` inside `writeTo(sink)` (lines 234–240) never checks `call.isCanceled()`, delaying cancellation until socket buffer failure.

### 1.5 Off-Thread Viewer & `PdfRenderer` Lifecycle Crashes

* **What the plan proposes**:
  * Compute `SyntaxHighlighter.highlight(...)` and `parseMarkdownBlocks(...)` via `produceState` / `withContext(Dispatchers.Default)`.
  * Render `PdfDocumentViewer` pages on `Dispatchers.IO` inside `LaunchedEffect(rendererHolder, pageIndex)` and *"safely manage bitmap lifecycles"*.
* **Why it is flawed / incomplete**:
  * **Native crash / `IllegalStateException` race in `PdfDocumentViewer`**: `android.graphics.pdf.PdfRenderer` is **not thread-safe** and forbids closing the renderer while a page is open or rendering. In `ViewerScreen.kt` (lines 562–594), `DisposableEffect(rendererHolder)` calls `renderer.close()` immediately on the main thread when leaving the screen. If `LaunchedEffect` is mid-render on `Dispatchers.IO`, concurrent `page.render()`/`page.close()` + `renderer.close()` causes `IllegalStateException: Already closed` or a native `libpdfium` `SIGSEGV`. Opening `ParcelFileDescriptor` + `PdfRenderer(fd)` itself is also still synchronous on the main thread during composition (`remember(pdfFile)`). Both opening, rendering, and closing must be serialized (e.g., via a `Mutex` or single-threaded `Dispatchers.IO.limitedParallelism(1)` dispatcher) so `close()` waits for any active render to finish.
  * **Bitmap `.recycle()` hazard**: If *"safely manages bitmap lifecycles"* includes calling `oldBitmap.recycle()` when `renderedBitmap` updates, Compose's Hardware Renderer may still reference that `Bitmap` on the current display list frame, triggering `Canvas: trying to use a recycled bitmap`. On API 26+, let GC reclaim unreferenced bitmaps (or cap scale/resolution cleanly) rather than calling `recycle()` while a `Bitmap` is bound to Compose `Image`.
  * **Large file main-thread freeze remains**: `MiniserveClient.fetchRawText` allows files up to **4 MB** (`maxBytes = 4L * 1024L * 1024L`), and `SyntaxHighlighter` skips highlighting above `150_000` chars. Even after moving `SyntaxHighlighter` to `Dispatchers.Default`, `CodeViewerBody` (`ViewerScreen.kt` lines 473–493) passes the entire text and `(1..lines.size).joinToString("\n")` into **two monolithic `Text` composables** inside a `SelectionContainer`. Measuring a single multi-megabyte `Paragraph` on the main thread still freezes Compose layout; large code/log files need chunked or line-windowed `LazyColumn` rendering.
  * **`MarkdownDocumentView` in `EditorScreen` still parses on the main thread**: Even if `ViewerScreen` runs `parseMarkdownBlocks` in `produceState`, `MarkdownDocumentView` (`MarkdownRenderer.kt`) takes raw `markdown: String`, runs `parseMarkdownBlocks` synchronously when invoked from `EditorScreen`'s live preview, and runs `SyntaxHighlighter.highlight` synchronously inside every `CodeBlock` item during composition.

### 1.6 Architecture & Navigation Gaps ("Injected Coordinators" & "Single-Source-of-Truth Routes")

* **What the plan proposes**: Split `MainViewModel` into `ConnectionManager`, `BrowserManager`, `DocumentSessionManager`, and `TransferQueueManager` *"injected into `MainViewModel`"*, with *"single-source-of-truth navigation arguments"*.
* **Where the plan falls short**:
  * **Missing DI / Factory mechanism**: `MainActivity.kt` (line 48) uses `val viewModel: MainViewModel = viewModel()`, which invokes Android's `AndroidViewModelFactory` (requiring an `(Application)` constructor). There is no Hilt, Koin, or custom `ViewModelProvider.Factory` in `app/build.gradle.kts`. Changing `MainViewModel`'s constructor to accept injected coordinators without introducing a `ViewModelProvider.Factory` / `AppContainer` will crash at runtime.
  * **Unresolved circular coupling & stale directory refreshes**: Both `DocumentSessionManager` (on `saveEditor`) and `TransferQueueManager` (on `launchUploadJob` completion) currently call `refreshCurrentDirectory()` on the browser. If the user starts an upload in `/docs` and navigates to `/photos` (or switches servers) before the upload finishes, `refreshCurrentDirectory()` refreshes `/photos` unnecessarily—or misses `/docs` if they return. Coordinators should emit domain events (`UploadCompleted(targetActionUrl)`) or pass target directory URLs rather than holding direct circular callbacks to `BrowserCoordinator`.
  * **Split-brain navigation & process death bug left unsolved**: `MainActivity.kt` (lines 238–314) currently pre-populates global singletons `_viewerState` / `_editorState` *before* calling `navController.navigate(ViewerRoute(...))` / `EditorRoute(...)`, while `ViewerRoute` only reads `route` inside `onEditClick`/`onDownloadClick` and renders from `viewerState`. On Android process death + restoration:
    * `NavHost` restores `ViewerRoute` / `EditorRoute` / `BrowserRoute`, **but `activeEndpoint`, `viewerState`, and `editorState` are all `null`/empty** because they are not persisted in `SavedStateHandle` or keyed by `serverProfileId` in the route.
    * The plan mentions *"single-source-of-truth navigation arguments"* in the bullet summary but never updates `NavRoutes.kt` (e.g., adding `endpointId` / triggering `LaunchedEffect(route)` or reading `SavedStateHandle.toRoute<...>()`).

### 1.7 `PullToRefreshBox` Pitfalls on Compose BOM `2024.09.00`

* **What the plan proposes**: Wrap `BrowserScreen` with Material 3 `PullToRefreshBox` and `isRefreshing`.
* **Trap in BOM `2024.09.00` (Material3 `1.3.0` / Foundation `1.7.0`)**:
  * Material 3 `1.3.0` had known `PullToRefreshBox` nested-scroll / state-machine race issues where rapidly toggling `isRefreshing` (or cancelling a directory load) could leave the pull indicator stuck.
  * `PullToRefreshBox` only triggers on nested scroll gestures from a **vertically scrollable child**. In `BrowserScreen.kt`, when `listing.singleFileDetected` (`SingleFileModeCard`), `state.errorMessage` without entries, or `listing == null` loading view is displayed, the content is a non-scrollable `Column`/`Box`, meaning pull-to-refresh will silently fail to gesture unless those states sit in a `Modifier.verticalScroll(rememberScrollState())` container.

---

## 2. Critical Existing Bugs in `repomix-output.xml` Missed by the Plan

1. **Redundant Double Download + Jsoup Parse on Every Markdown File (`MainViewModel.kt:567–572`)**:
   * `openViewer` for `ViewerKind.MARKDOWN` fetches `client.fetchRawText(endpoint, fileUrl)` AND THEN calls `client.fetchViewerHtml(endpoint, fileUrl)`, downloading the entire `.md` file a second time and feeding raw Markdown text into `Jsoup.parse(...)` via `MiniserveHtmlParser.isMiniserveViewerHtml`.
   * Upstream `miniserve` **does not render individual `.md` files into HTML viewer pages** (only `README.md` inside directory listings). That entire second request and `"Server View"` tab path is dead/wasted work on every Markdown preview.
2. **DataStore Default Sort Settings Silently Dropped (`MainViewModel.kt:134–150`)**:
   * `userSettings` uses `.stateIn(..., initialValue = UserSettings())`. In `init`, `userSettings.collect` immediately receives the synchronous `UserSettings()` default before DataStore finishes reading from disk, sets `lastLoadedPrefsInitialized = true`, and **never applies the persisted `defaultSortMethod` or `defaultSortOrder`** when DataStore's real emission arrives. `connectToEndpoint` also reads `userSettings.value` before DataStore has necessarily emitted.
3. **Destructive Data Loss on 409 "Replace" (`MainViewModel.kt:744–752`)**:
   * When `EditorScreen` hits `409 Conflict` and the user chooses **Replace**, `saveEditor` executes `client.deleteItem(endpoint, state.rmAction)` **before** calling `client.uploadTextContent(...)`. If the subsequent upload fails (network error, timeout, 403 upload restriction), **the original file on the server is permanently deleted**. Also, if the server uses `--on-duplicate-files rename`, `uploadTextContent` succeeds by renaming to `file-1.ext` while `EditorUiState` inaccurately reports the original `fileName` as saved.
4. **Stale `ViewerScreen` After Editing (`MainActivity.kt:283–305`)**:
   * Navigating `ViewerScreen -> EditorScreen -> Save -> Back` leaves `ViewerScreen` displaying the pre-edit `rawText` because `ViewerScreen` never reloads upon returning from `EditorRoute`.
5. **Double Directory HTML Fetch on Every Upload / Mkdir / Delete (`OkHttpClientFactory.kt` + `MiniserveClient.kt`)**:
   * `OkHttpClientFactory` sets `.followRedirects(true)`. When `uploadFile`, `createDirectory`, or `deleteItem` receives `303 See Other` from `miniserve`, OkHttp automatically follows the redirect and downloads the full directory HTML page, discards it, and then `MainViewModel` calls `refreshCurrentDirectory()` to fetch the exact same directory HTML page a second time. Using `.followRedirects(false)` for mutating POST requests avoids this duplicate fetch.
6. **`URLDecoder.decode` Corrupts `+` in Filenames (`MiniserveHtmlParser.kt:234`)**:
   * `extractRelativePath` calls `URLDecoder.decode(rel, ...)` on `HttpUrl.encodedPath`, turning `+` into a space (`c++.cpp` -> `c  .cpp`). Use `HttpUrl.pathSegments` (which OkHttp decodes per RFC 3986 without treating `+` as space) instead of `URLDecoder`.
7. **Line-Number Gutter Misalignment Under Word Wrap (`ViewerScreen.kt:473–491`, `EditorScreen.kt:343–351`)**:
   * Both viewers render `(1..lineCount).joinToString("\n")` in a sibling `Text` beside the main `Text` / `BasicTextField`. Whenever word wrap wraps any line onto multiple visual rows, every subsequent line number shifts out of alignment.
8. **Conflicting Keyboard Insets in `EditorScreen` (`MainActivity.kt:121`, `EditorScreen.kt:106`, `AndroidManifest.xml:23`)**:
   * `MainActivity` sets `contentWindowInsets = WindowInsets.safeDrawing` (which already includes `ime`), calls `consumeWindowInsets(innerPadding)`, while `EditorScreen` ALSO adds `.imePadding()` and `AndroidManifest.xml` specifies `android:windowSoftInputMode="adjustResize"`.
9. **Dead UI & Duplicate Profiles in `ConnectScreen` (`ConnectScreen.kt:298–319`, `ServerRepository.kt`)**:
   * Skipping `checkHealth` on normal connection makes `ConnectScreen`'s `healthCheckPassed` status banner (`"Healthcheck skipped; probing listing directly"`) obsolete unless removed/refactored.
   * `ServerRepository.saveOrUpdate` matches `findByUrl` without normalizing trailing slashes (`http://host:8080` vs `http://host:8080/`) and ignores URL collisions when `id != 0L`, allowing duplicate `ServerProfile` rows.
10. **Leaked Resources (`pdf_preview` cache & `WebView` in `LazyColumn`)**:
    * `MainViewModel.kt:597` writes timestamped PDFs to `cacheDir/pdf_preview/` that are never evicted/deleted.
    * `ReadmePreviewCard` (`BrowserScreen.kt:1060–1101`) embeds an Android `WebView` directly inside `LazyColumn` without calling `webView.destroy()` on dispose and uses `baseUrl = null`, breaking relative links/images inside `README.md`.

---

## 3. Recommended Adjustments to the Plan

| Plan Area | Change Needed Before Implementation |
| :--- | :--- |
| **Editor State** | Migrate `EditorScreen` to Compose Foundation `1.7.0`'s **`BasicTextField(state: TextFieldState)` + `UndoState`** (or keep `TextFieldValue` in UI-local `MutableState`, never in `StateFlow`). Define explicit symbol-bar behavior (separate paired buttons vs. smart-wrap on selection). |
| **Browser Filtering** | Remove the dual `localFilterQuery`/`serverSearchQuery` split and stop assuming `?search=` is recursive. Use single-source local filtering on `listing.entries` (with optional server `?search=` only if explicitly desired as a refresh action). |
| **OkHttp & Coil** | Maintain **one** shared `ImageLoader` delegating via `Call.Factory` (or call `shutdown()` on replacement). Cache `OkHttpClient` by `(origin, username, password, allowInsecureTls)` with host-scoped auth headers, evict on profile edit/delete, use `.followRedirects(false)` on POST mutations, and raise archive download timeouts. |
| **Transfers** | Keep `SHA-256` inside `Semaphore(3)` (accepting two-pass read for `X-File-Hash` pre-body headers) or omit `X-File-Hash`. Throttle on `>= 100 ms` OR completion (never `AND 1%`). Use `System.nanoTime()` / `TimeSource.Monotonic`. Use `remove(id, job)` / `remove(id, call)` to fix cancel/retry races, and prepare `MediaStore` targets inside the semaphore permit. |
| **Viewer & PDF** | Drop the redundant `fetchViewerHtml` Markdown round-trip. Guard `PdfRenderer` open/render/close behind a `Mutex` or single-thread dispatcher so `close()` cannot race `render()`, avoid `Bitmap.recycle()` while bound to Compose UI, and migrate large code viewing (`> ~50 KB`) to line-chunked `LazyColumn`. |
| **Coordinators & Nav** | Pass an `AppContainer` + `ViewModelProvider.Factory` to `MainViewModel`, decouple coordinator refreshes via events/target paths, and persist `endpointId` / route params via `SavedStateHandle` (plus reload `ViewerScreen` after returning from an edit). |
| **Settings Init Bug** | Fix `MainViewModel.init` to await the first real DataStore emission (or drop `initialValue` race) before initializing sort defaults. |
