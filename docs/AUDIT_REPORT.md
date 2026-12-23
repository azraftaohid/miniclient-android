# MiniClient Technical Audit Report

## 1. Scope and Method

### 1.1 Target Repository and Baseline State
- **Target repository**: `/home/coder/project/miniclient-android`
- **Branch / Commit audited**: `main` at `72a5f1b82dc33ca932863e37072a71126c91e0ed` (`feat: improve server management and app settings`)
- **Initial `git status`**: clean working tree (`On branch main`, up to date with `origin/main`, nothing to commit).
- **Owner's description under verification**: *"Client app for browsing, viewing, uploading, downloading, and editing content served by miniserve."*
- **Reference server source**: `/home/coder/project/miniserve`
  - Local `HEAD`: `12d639568efa63430c5f8f47253c993f1e4b2add` (`v0.35.0-39-g12d6395`), `Cargo.toml` version `0.35.0-azraftaohid.5` (fork at `origin = https://github.com/azraftaohid/miniserve.git`).
  - Upstream reference inspected via git history in the same repository: `upstream/master` (`68b6f06`) and release tag `v0.35.0` (`https://github.com/svenstaro/miniserve`).
  - Owner's development server (used for runtime checks, Section 1.5): `miniserve` `0.35.0-azraftaohid.5` run with `--viewers --exclude /private --include /private/shared/docs`, without upload, mkdir, or delete enabled.
  - Version and launch flags of any other server the owner uses: **unknown**.
- **Read-only audit constraint**: All build, test, and lint commands were executed against an unmodified copy of the repository in `/tmp/miniclient-audit-build`. No files in the target repository were modified other than creating `docs/AUDIT_REPORT.md`.

### 1.2 Method
The audit followed seven sequential phases:
1. **Inventory**: Enumerated all 74 tracked files, read all first-party source, manifest, resource, build, configuration, and test files in full, inspected binary/generated assets for format and purpose, and executed isolated build/test/lint tasks.
2. **Behavior tracing**: Traced every user-visible capability end to end from `MainActivity` and Compose screens through coordinators, repositories, and network/storage helpers, including error paths, partial/unreachable code, and comparison against the owner's description.
3. **Server contract verification**: Extracted every HTTP, HTML DOM, header, query-parameter, and redirect assumption made by MiniClient and checked each against both `miniserve` `0.35.0-azraftaohid.5` (`HEAD` `12d6395`) and upstream `svenstaro/miniserve` `v0.35.0` / `upstream/master` (`68b6f06`).
4. **Evaluation**: Derived six audit areas directly from phases 1–3 and recorded evidence-backed strengths and problems.
5. **Blind-spot check**: Cross-checked findings against all 9 quality characteristics in **ISO/IEC 25010:2023** and all 8 control groups in **OWASP MASVS (v2.0 / v2.1)**, returning to the codebase to verify unexamined controls (caches, WebView settings, keyboard flags, accessibility, localization, binary resources).
6. **Challenge & review validation**: Re-opened cited lines for findings to verify exact line numbers, test counter-arguments, and calibrate severity (one candidate High finding, `PROT-04`, was downgraded to Medium during the initial pass). A subsequent validation pass against app and `miniserve` sources, dependency/SDK sources (`coil-base` 2.7.0, `okhttp` 4.12.0, `actix-web-httpauth` 0.8.3, Android SDK `WebSettings`/`ImageDecoder`), and Compose compiler output corrected overstated mechanisms, removed an unsupported HTTPS-downgrade soundness claim, added 12 previously missed findings, and defined the severity scale in Section 1.6.
7. **Runtime verification**: Reproduced findings with JVM tests against a loopback stub server, then in the running app on an Android emulator against live `miniserve` (Section 1.5).

### 1.3 Commands Run and Results
All Gradle commands ran in `/tmp/miniclient-audit-build` using cached Gradle `9.3.1` (`/home/coder/.gradle/wrapper/dists/gradle-9.3.1-bin/.../gradle`), JDK `21.0.11` (`/home/coder/.jdks/jbr-21.0.11`), and `ANDROID_HOME=/home/coder/Android/Sdk` on `Linux 7.0.0-1017-oracle aarch64`.

| Command | Outcome | Key Output |
| :--- | :--- | :--- |
| `gradle testDebugUnitTest --no-daemon --stacktrace` | **Failed (exit 1)** | Compiled debug & unit-test Kotlin (4 compiler warnings); 7 tests ran: 6 passed (`ExampleUnitTest` x1, `MiniserveProtocolTest` x5), 1 failed (`ExampleRobolectricTest`: `AssertionError: The Robolectric native runtime is not supported on Linux (aarch64)`). |
| `gradle assembleDebug --no-daemon` | **Failed (exit 1)** | Compiled and dexed successfully; failed at `:app:validateSigningDebug` (`Keystore file '/tmp/miniclient-audit-build/debug.keystore' not found for signing config 'debugConfig'`). |
| `gradle assembleDebugAndroidTest --no-daemon` | **Failed (exit 1)** | Failed at `:app:validateSigningDebugAndroidTest` (same missing `debug.keystore`). |
| `gradle compileDebugAndroidTestKotlin --no-daemon` | **Passed (exit 0)** | `ExampleInstrumentedTest.kt` compiled cleanly. |
| `gradle assembleRelease --no-daemon` | **Failed (exit 1)** | `compileReleaseKotlin`, `dexBuilderRelease`, `mergeDexRelease`, and `lintVitalRelease` passed (same 4 compiler warnings); failed at `:app:packageRelease` (`storeFile` `/tmp/miniclient-audit-build/my-upload-key.jks` does not exist). |
| `gradle lintDebug --no-daemon` | **Passed (exit 0)** | 0 errors, 58 warnings (`lint-results-debug.xml`): 38 dependency/Gradle version warnings, 7 `UnusedResources` (`colors.xml`), 5 `IconLauncherShape`, 4 `UseKtx`, 2 `IconLocation`, 1 `OldTargetApi`, 1 `RedundantLabel`. |
| `CARGO_TARGET_DIR=/tmp/miniserve-target cargo build --offline --locked` (in `~/project/miniserve`) | **Failed (exit 101)** | `error: linker 'cc' not found` (no C linker installed on host). The runtime checks in Section 1.5 used a debug binary built separately by the owner. |

### 1.4 Items Not Executed or Checked
- **Downloads on Android 7.0–9.0 (API 24–28)**: The available emulator runs API 37, so `XFER-01` remains `Inferred`.
- **Authentication, TLS, and redirect behavior on a device**: `PROT-03`, `PROT-09`, `PROT-10`, and `SEC-01` through `SEC-06` were not exercised in the running app. `PROT-03`, `PROT-10`, `SEC-06`, and the port-matching part of `SEC-03` were reproduced only in JVM tests.
- **Upstream `miniserve` `v0.35.0`**: Checked from source only; every live run used the fork.
- **Instrumented tests**: `ExampleInstrumentedTest` was compiled but not run.
- **Robolectric unit test (`ExampleRobolectricTest`)**: Could not execute on this `Linux (aarch64)` host due to Robolectric's unsupported native runtime on ARM64 Linux.
- **Signed release APK size and runtime behavior**: Could not package a release APK without `my-upload-key.jks` and signing credentials.

### 1.5 Runtime Verification
All runs used temporary copies of the repository, unmodified in `app/src/main`, with a throwaway `debug.keystore`.

- **JVM tests**: The app's coordinators and HTTP client were driven against a stub HTTP/HTTPS server on `127.0.0.1`.
- **Device**: A debug APK ran on an Android 17 (API 37) emulator. Browsing was checked against the owner's development server. Tests needing uploads or deletes used the same `miniserve` build on a disposable folder with `-u -R -U --readme` (plus `-H` or `--directory-size` in some runs), behind a loopback proxy that logged requests and could delay or fail uploads.

| Finding | Reproduced in | Observed |
| :--- | :--- | :--- |
| `PROT-01` | Device | The default listing ran from `uploads` to `dir with spaces`. |
| `PROT-02` | JVM, Device | The file was removed on the server, no listing request followed, and the entry stayed visible. |
| `PROT-03` | JVM | `301`, `302`, and `307` to a page returning `200` were each reported as a successful save. |
| `PROT-07` | Device | The `DirSize` badge appeared on a server without `--directory-size`. |
| `PROT-10` | JVM | The redirected request carried no `Authorization` header and the connection failed with `401`. |
| `EDIT-01` | JVM, Device | With the upload failing after the delete, the server file was gone. |
| `EDIT-02` | JVM | An unrelated `report-final.txt` took over the editor after saving `report.txt`. |
| `EDIT-05` | JVM, Device | Rotation emptied a renamed new file, and emptied the editor after a failed Replace. An existing file with an unchanged name kept its text. |
| `EDIT-06` | JVM, Device | `E9` and `FC` were saved as `EF BF BD`. |
| `EDIT-07` | JVM, Device | A file that failed to load was saved as 0 bytes. |
| `EDIT-08` | JVM, Device | After a slow save of `apple.txt`, the text of `banana.txt` was saved into `apple.txt`. |
| `EDIT-09` | JVM, Device | Replace on a `b.txt` conflict deleted and rewrote `a.txt`. |
| `XFER-04` | JVM | An upload whose coroutine was cancelled partway still completed on the server. |
| `VIEW-01` | JVM, Device | Two identical requests were sent for slow loads, and for most text files opened on the device without added delay. |
| `VIEW-02` | Device | The README reloaded only on keystrokes that changed the match count, and not on folder-size updates. A file link opened as `Single-File Endpoint`. A `#anchor` link did nothing. |
| `VIEW-06` | JVM, Device | The loading flag cleared while a newer load was still running (JVM). Tapping Browse at root refetched the listing (Device). |
| `VIEW-07` (3), `VIEW-10` | JVM | A profile saved after deletion was not stored. A profile with a duplicate URL replaced the existing one. |
| `SEC-03` (2) | JVM | Credentials were attached to `http://host:8443` for an `https://host:8443` base. |
| `SEC-06` | JVM | The saved base URL changed from `https` to `http`, and the next request carried credentials. |

### 1.6 Severity and Verification Scale
- **Critical**: Unrecoverable loss or destruction of user data through a normal app flow on a server that allows editing (upload and delete enabled, other settings at their defaults), or default-enabled exposure of user credentials outside the app's local sandbox (e.g., cloud backup / unencrypted off-device extraction).
- **High**: Loss of a core advertised capability on supported devices, data loss or silent file corruption triggered by routine user actions (e.g., device rotation, editing non-UTF-8 files), major protocol breakage on default server configurations, or complete bypass of a core security control (even when opt-in, such as trust-all TLS).
- **Medium**: Material functional defect, a build or test gap that blocks clean builds or makes changes unsafe, misleading or corrupted state under specific flows or server flags, significant reliability/performance degradation on realistic inputs, or defense-in-depth security weakness.
- **Low**: Minor UX inconsistency, narrow edge-case defect, secondary security hardening gap, or other build/codebase hygiene issue with limited direct user impact.
- **Verification tags**: `Verified` = confirmed directly from first-party source, `miniserve` source, dependency/SDK source, or executed tests/builds; `Inferred` = reasoned from directly observed code/XML mismatches and library contracts without runtime execution on the affected OS API level.

---

## 2. Inventory

### 2.1 Languages, Toolchain, and SDK Levels
- **Primary language**: Kotlin `2.2.10` (`gradle/libs.versions.toml:11`, Kotlin Compose and Serialization plugins).
- **Build system**: Gradle `9.3.1` (`gradle/wrapper/gradle-wrapper.properties:3`), Android Gradle Plugin `9.1.1` (`gradle/libs.versions.toml:2`), KSP `2.3.5` (`gradle/libs.versions.toml:13`). Note: `gradlew`, `gradlew.bat`, and `gradle/wrapper/gradle-wrapper.jar` are absent from the repository (verified via `git ls-files`).
- **Java compatibility**: Java 11 source/target (`app/build.gradle.kts:59-62`).
- **Android identifiers & SDK levels** (`app/build.gradle.kts:13-24`):
  - `namespace`: `"com.example"`
  - `applicationId`: `"com.aistudio.miniclient.mnsrvx"`
  - `compileSdk`: API `36` minor `1` (`release(36) { minorApiLevel = 1 }`)
  - `minSdk`: `24` (Android 7.0)
  - `targetSdk`: `36` (Android 16)
  - `versionCode`: `1`, `versionName`: `"1.0"`
- **Build features**: `compose = true`, `buildConfig = true`, `android.nonTransitiveRClass = true`, `org.gradle.caching = true`, `org.gradle.configuration-cache = true`, `kotlin.compiler.execution.strategy = in-process` (`app/build.gradle.kts:63-66`, `gradle.properties:19-26`).

### 2.2 Build Variants and Signing
- **Flavors**: None.
- **Build types** (`app/build.gradle.kts:44-57`):
  - `debug`: signed with custom `debugConfig` pointing to `${rootDir}/debug.keystore` (`storePassword = "android"`, `keyAlias = "androiddebugkey"`, `keyPassword = "android"`, `app/build.gradle.kts:36-41`). `debug.keystore` is gitignored (`.gitignore:18`) and absent from the repo.
  - `release`: `isCrunchPngs = false`, `isMinifyEnabled = false`, `proguardFiles` default optimize + `app/proguard-rules.pro` (contains only commented-out template lines), signed with `release` config reading `KEYSTORE_PATH` (default `${rootDir}/my-upload-key.jks`), `STORE_PASSWORD`, `KEY_PASSWORD`, `keyAlias = "upload"` (`app/build.gradle.kts:29-35, 45-52`).
- **Dependency metadata**: `dependenciesInfo { includeInApk = false; includeInBundle = true }` (`app/build.gradle.kts:68-71`).

### 2.3 Plugins and Dependencies
#### Active Gradle Plugins (`build.gradle.kts:2-8`, `app/build.gradle.kts:3-10`)
| Plugin | Version | Used? | Evidence |
| :--- | :--- | :--- | :--- |
| `com.android.application` | `9.1.1` | Yes | Android app module (`app/build.gradle.kts:4`). |
| `org.jetbrains.kotlin.plugin.compose` | `2.2.10` | Yes | Jetpack Compose UI across all screens (`app/build.gradle.kts:5`). |
| `org.jetbrains.kotlin.plugin.serialization` | `2.2.10` | Yes | `@Serializable` on `NavRoutes.kt:5-37` and `MiniserveModels.kt:85`. |
| `com.google.devtools.ksp` | `2.3.5` | Yes | Generates Room `AppDatabase_Impl` and `ServerProfileDao_Impl` (`app/build.gradle.kts:145`). |
| `com.google.android.libraries.mapsplatform.secrets-gradle-plugin` | `2.0.1` | **No** | Configured for `.env` / `.env.example` (`app/build.gradle.kts:74-80`), but `.env.example` only has a commented `GEMINI_API_KEY` placeholder and generated `BuildConfig.java` contains zero secret fields. |
| `com.google.gms.google-services` | `4.5.0` | **No** | No `google-services.json`, no Firebase dependencies active; emits missing-file warning every build (`MissingGoogleServicesStrategy.WARN`, `app/build.gradle.kts:82`, `gradle.properties:28`). |
| `org.gradle.toolchains.foojay-resolver-convention` | `1.0.0` | Settings | Configured in `settings.gradle.kts:15`. |

#### Active Dependencies (`app/build.gradle.kts:87-147`, `gradle/libs.versions.toml`)
| Dependency | Declared Version | Config | Used in Source? | Notes |
| :--- | :--- | :--- | :--- | :--- |
| `androidx.compose:compose-bom` | `2024.09.00` | `implementation` / `androidTest` | Yes | Pins Compose UI/Foundation `1.7.0`, Material3 `1.3.0`; UI and Foundation resolve to `1.7.2` in the debug build. |
| `androidx.activity:activity-compose` | `1.10.1` | `implementation` | Yes | `ComponentActivity`, `setContent`, `enableEdgeToEdge`, `BackHandler`, `rememberLauncherForActivityResult`. |
| `androidx.compose.material:material-icons-core` | BOM | `implementation` | Yes | Redundant alongside `material-icons-extended`. |
| `androidx.compose.material:material-icons-extended` | BOM | `implementation` | Yes | Extensive Material icons across all screens. |
| `androidx.compose.material3:material3` | BOM | `implementation` | Yes | Material 3 components and `PullToRefreshBox`. |
| `androidx.compose.ui:ui` | BOM | `implementation` | Yes | Core Compose UI, layout, text, gestures. |
| `androidx.compose.ui:ui-graphics` | BOM | `implementation` | Yes | `Color`, `Brush`, `SolidColor`, `asImageBitmap`, `graphicsLayer`. |
| `androidx.compose.ui:ui-tooling-preview` | BOM | `implementation` | **No** | Searched `app/src/` for `@Preview`: 0 matches. |
| `androidx.core:core-ktx` | `1.18.0` | `implementation` | Yes | `FileProvider`, `WindowCompat`. |
| `androidx.datastore:datastore-preferences` | `1.1.7` | `implementation` | Yes | `SettingsRepository.kt`. |
| `androidx.lifecycle:lifecycle-runtime-compose` | `2.8.7` | `implementation` | Yes | `collectAsStateWithLifecycle`. |
| `androidx.lifecycle:lifecycle-runtime-ktx` | `2.8.7` | `implementation` | Yes | Lifecycle runtime support. |
| `androidx.lifecycle:lifecycle-viewmodel-compose` | `2.8.7` | `implementation` | Yes | `viewModel(...)`, `MainViewModel`. |
| `androidx.navigation:navigation-compose` | `2.8.9` | `implementation` | Yes | `NavHost`, type-safe routes (`toRoute`, `hasRoute`). |
| `androidx.room:room-runtime`, `room-ktx`, `room-compiler` (`ksp`) | `2.7.0` | `implementation` / `ksp` | Yes | `AppDatabase`, `ServerProfile`, `ServerProfileDao`. |
| `io.coil-kt:coil-compose` | `2.7.0` | `implementation` | Yes | `ImageLoader`, `SubcomposeAsyncImage`, `ImageRequest`; transitively upgrades OkHttp to `4.12.0` and Okio to `3.9.0` (verified in `coil-base-2.7.0.pom`). |
| `org.jsoup:jsoup` | `1.18.3` | `implementation` | Yes | `MiniserveHtmlParser.kt`, `MiniserveClient.kt`. |
| `org.jetbrains.kotlinx:kotlinx-coroutines-android`, `core` | `1.10.2` | `implementation` | Yes | Coroutines, `StateFlow`, `SharedFlow`, `Mutex`, `Semaphore`. |
| `org.jetbrains.kotlinx:kotlinx-serialization-json` | `1.8.0` | `implementation` | Partial | `@Serializable` used by Navigation Compose routes; `Json` serializer never used (`org.json.JSONObject` is used in `MiniserveClient.kt:149`). |
| `com.squareup.okhttp3:okhttp` | `4.10.0` | `implementation` | Yes | HTTP client; transitively resolved to `4.12.0` via Coil `2.7.0`. |
| `com.squareup.okhttp3:logging-interceptor` | `4.10.0` | `implementation` | **No** | Searched `app/src/` for `HttpLoggingInterceptor` / `okhttp3.logging`: 0 matches. |
| `junit:junit` | `4.13.2` | `testImplementation` | Yes | `ExampleUnitTest`, `MiniserveProtocolTest`, `ExampleRobolectricTest`. |
| `org.robolectric:robolectric` | `4.16.1` | `testImplementation` | Yes | `ExampleRobolectricTest.kt` (1 smoke test; fails on `aarch64` Linux). |
| `androidx.test:core` | `1.6.1` | `testImplementation` | Yes | `ApplicationProvider` in `ExampleRobolectricTest.kt`. |
| `androidx.test.ext:junit` | `1.3.0` | `test` / `androidTest` | Partial | Used in `androidTest` (`AndroidJUnit4`); unused in `test`. |
| `androidx.compose.ui:ui-test-junit4` | BOM | `test` / `androidTest` | **No** | Searched `app/src/` for `createComposeRule` / `compose.ui.test`: 0 matches. |
| `org.jetbrains.kotlinx:kotlinx-coroutines-test` | `1.10.2` | `testImplementation` | **No** | Searched `app/src/` for `runTest` / `coroutines.test`: 0 matches. |
| `androidx.test.espresso:espresso-core` | `3.7.0` | `androidTestImplementation` | **No** | Searched `app/src/` for `espresso`: 0 matches. |
| `androidx.test:runner` | `1.6.2` | `androidTestImplementation` | Runtime | Configured via `testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"` (`app/build.gradle.kts:23`); not imported directly. |
| `androidx.compose.ui:ui-test-manifest`, `ui-tooling` | BOM | `debugImplementation` | **No** | No Compose UI tests or `@Preview` composables exist. |

Additionally, `app/build.gradle.kts:88-146` retains **19 commented-out dependencies** (Firebase BOM/AI/Firestore/Auth/AppCheck, CameraX, Accompanist Permissions, Retrofit, Moshi + codegen, Play Services Location, Credential Manager/GoogleID) whose definitions remain in `gradle/libs.versions.toml` (totaling 53 catalog library entries).

### 2.4 Tests and Tooling
- **Unit tests (`app/src/test/java/com/example/`)**: 3 files, 250 lines, 7 test methods total:
  - `ExampleUnitTest.kt` (16 lines): 1 boilerplate test (`2 + 2 == 4`).
  - `ExampleRobolectricTest.kt` (21 lines): 1 Robolectric test reading `R.string.app_name` (`@Config(sdk = [36])`).
  - `MiniserveProtocolTest.kt` (213 lines): 5 unit tests covering `MiniserveHtmlParser.parseDirectoryListing` (with synthetic HTML), `FileTypeUtils` + `MiniserveClient.normalizeEndpointUrl`, `+` preservation + `sha256AndSize`, `parseMarkdownBlocks`, and `UserSettings` defaults.
- **Instrumented tests (`app/src/androidTest/java/com/example/`)**: 1 file, 22 lines:
  - `ExampleInstrumentedTest.kt`: 1 boilerplate test asserting `BuildConfig.APPLICATION_ID == appContext.packageName`.
- **Static analysis / CI**: No `.github/workflows/`, no ktlint/detekt/Spotless config, no custom lint config (verified via `git ls-files`). Standard Android Lint is available via Gradle `lintDebug` / `lintVitalRelease`.

### 2.5 Repository File Layout and Line Counts
Total tracked files: **74** (26,612 text lines; 2,190,165 bytes total).

| Category | Files | Text Lines | Bytes | Paths |
| :--- | ---: | ---: | ---: | :--- |
| Kotlin main source | 30 | 9,246 | 392,104 | `app/src/main/java/com/example/**` |
| Kotlin unit tests | 3 | 250 | 10,176 | `app/src/test/java/com/example/*.kt` |
| Kotlin instrumented tests | 1 | 22 | 643 | `app/src/androidTest/java/com/example/*.kt` |
| Manifest | 1 | 42 | 1,649 | `app/src/main/AndroidManifest.xml` |
| XML resources | 10 | 80 | 3,003 | `app/src/main/res/{drawable,mipmap-anydpi-v26,values,xml}/*.xml` |
| Binary resources | 15 | 0 | 1,168,336 | 2 JPEGs (`ic_miniserve_fg.jpg` 352 KB 1024×1024, `img_endpoint_hero.jpg` 489 KB 1376×768), 3 static TTF fonts (`inter.ttf`, `jetbrains_mono.ttf`, `space_grotesk.ttf`), 10 launcher PNGs (`mipmap-{mdpi..xxxhdpi}`). |
| Build & project config | 11 | 379 | 17,263 | Root/app Gradle scripts, `gradle.properties`, `libs.versions.toml`, `gradle-wrapper.properties`, `proguard-rules.pro`, `.gitignore`, `.env.example`, `metadata.json`. |
| Committed AI Studio artifacts | 3 | 16,593 | 596,991 | `public/assets/aistudio/aistudio-20261116-01_dfaaaab3.md` (132 L), `aistudio-20261116-02_7d2c2e22.md` (96 L), `repomix-output_e9ae75ac.xml` (16,365 L — Repomix dump of `miniserve` `0.35.0-azraftaohid.5`). |
| **Total** | **74** | **26,612** | **2,190,165** | |

---

## 3. Behavior as Implemented

Entry point: `com.example.MainActivity` (`AndroidManifest.xml:18-29`, `MainActivity.kt:71-89`), a single-Activity Compose app hosting a 6-destination `NavHost` (`NavRoutes.kt:5-37`) with adaptive top-level navigation (`NavigationBar` below `600.dp`, `NavigationRail` at `>= 600.dp`, `MainActivity.kt:207-247`).

### 3.1 Capability Matrix and End-to-End Traces

| # | Capability | Status | End-to-End Trace & Failure Behavior |
| :-: | :--- | :--- | :--- |
| 1 | **App Cold Start & Process-Death Restoration** | **Partial** | `MainActivity.kt:112-120` waits on `startupReady` (blank `Surface`), while `MainViewModel.init` (`MainViewModel.kt:138-191`) loads `settingsRepository.settingsFlow.first()`. If `savedStateHandle["active_endpoint_id"]` is present, restores the `ServerProfile` from Room, starts on `BrowserRoute`, and loads `savedStateHandle["current_browse_url"]`. On cold start, follows `startupBehavior`: `LAST_OPENED` (default) opens the most recently connected profile at `endpoint.baseUrl` (not `lastPath`); `SPECIFIC_ENDPOINT` opens `startupEndpointId` (clearing the ID and falling back to `ConnectRoute` if deleted); `CONNECT_TAB` starts on `ConnectRoute`. `ViewerRoute` and `EditorRoute` restore endpoint via `route.endpointId` (`MainViewModel.kt:234-262`), but unsaved editor content is lost on process death and `TransferQueueCoordinator` state is lost. |
| 2 | **Endpoint Connection & Profile Management** | **Partial** | `ConnectScreen` (`ConnectScreen.kt:134-620`) collects URL (with 3 preset chips), optional label, Basic Auth username/password, and `allowInsecureTls`. `ConnectionCoordinator.connectFromForm` (`ConnectionCoordinator.kt:90-111`) normalizes the URL (`http://` prepended if missing), fetches the root listing via `MiniserveClient.fetchListing` with default sort, updates `baseUrl` scheme/port on same-host redirect (`resolveCanonicalBaseUrl`, including HTTPS→HTTP downgrades), upserts `ServerProfile` in Room (`ServerRepository.saveOrUpdate`, which silently overwrites or deletes another profile sharing the same URL), activates the endpoint, and navigates to `BrowserRoute`. Valid credentials fail with `401` if an `http://` endpoint redirects to `https://` because OkHttp drops `Authorization` on cross-scheme redirects. On `401`, calls `onPartialEndpointActivated` (overwriting `_activeEndpoint` even if another server was active) and shows an error banner without expanding the collapsed Auth section. On other errors, calls `checkHealth` for a reachability diagnostic. Saved cards support one-tap connect, Edit (without auto-expanding Auth/TLS), and immediate Delete (no confirmation, does not clear `_activeEndpoint` or `editingProfileId`, and `lastPath` is shown but never restored on connect). |
| 3 | **Directory Browsing, Navigation & Refresh** | **Partial** | `BrowserScreen` (`BrowserScreen.kt:135-840`) renders breadcrumbs, capability badges, error banner, pull-to-refresh (`PullToRefreshBox`), and a `LazyColumn` of `DirectoryEntryCard`s. Tapping a folder saves scroll position and calls `BrowserCoordinator.navigateToDirectory` (`BrowserCoordinator.kt:128-138`); Back button / system Back / breadcrumb click navigates up (`navigateUpDirectory`, restoring cached scroll position). Tapping Browse tab while on Browse calls `navigateToRootDirectory` (`BrowserCoordinator.kt:140-183`), whose `cleanAtRoot` scroll-to-top fast-path is unreachable because `listing.currentUrl` contains `?sort=...&order=...`. On `401`, displays an in-browser credentials dialog (`BrowserScreen.kt:798-837`) that updates Room and retries (`submitBasicAuthRetry`). |
| 4 | **Directory Sorting & Folders-First** | **Partial** | TopBar Sort menu (`BrowserScreen.kt:329-374`) selects `Name`, `Size`, or `Modified`, toggling `Ascending`/`Descending` and calling `BrowserCoordinator.setSort` -> `fetchListing` with `?sort=<method>&order=<order>`. Because `miniserve` reverses `Name` on `order=asc`, default `Name (Ascending)` displays entries **Z → A** and labels for Name are inverted (`miniserve:src/listing.rs:429-451`). `"Folders First"` toggles client-side grouping (`BrowserScreen.kt:521-525`) and persists to DataStore. |
| 5 | **Directory Filtering & Search** | **Partial** | Typing in the search bar filters `listing.entries` in memory (`BrowserScreen.kt:512-520`). Pressing `"Go"` or IME Search calls `BrowserCoordinator.submitSearch` (`BrowserCoordinator.kt:239-245`), setting `serverSearchActive = true` and sending `?search=<q>` to miniserve (non-recursive single-directory filter). Editing or backspacing the query afterward leaves `serverSearchActive = true`, disabling local filtering and keeping `listing.entries` truncated even when the field is emptied (hiding the `X` Clear icon). Tapping `X` (`clearSearch`) restores the full directory. |
| 6 | **Recursive Directory Sizes (`DirSize`)** | **Partial** | `MiniserveHtmlParser.kt:210-217` extracts `API_ROUTE` from `<script>` and `BrowserCoordinator.resolveDirSizes` (`BrowserCoordinator.kt:395-417`) sends up to 40 concurrent (max 4 via `Semaphore(4)`) `POST` requests with `{"DirSize": "<encodedPath>"}`, displaying non-`"-"` responses on folder cards. Because `miniserve` always emits `API_ROUTE` regardless of `--directory-size`, MiniClient always shows the `"DirSize"` badge and fires up to 40 wasted POSTs per folder when `--directory-size` is off. |
| 7 | **Directory Creation (`mkdir`) & Deletion (`rm`)** | **Partial** | When `mkdirEnabled`, FAB bottom sheet opens `"New Folder"` dialog -> `BrowserCoordinator.createDirectory` -> `MiniserveClient.createDirectory` (`POST <mkdirAction>` multipart `mkdir=<name>`, expecting `303`). When `entry.canDelete`, row menu `"Delete"` opens confirmation dialog -> `BrowserCoordinator.deleteEntry` -> `MiniserveClient.deleteItem` (`POST <rmAction>`, expecting `303`). **Deletion succeeds on server and shows snackbar, but `onDirectoryMutated(rmAction)` never refreshes the listing** because `matchesCurrentDirectory` compares the deleted item's path against the parent directory path (`BrowserCoordinator.kt:207-216, 450`). On failure, raw HTML+JS error pages are shown in snackbars on `/rm` errors and prefixed `/upload` errors. |
| 8 | **Inline README Preview** | **Partial** | When `miniserve --readme` includes `div#readme`, `BrowserScreen.kt:581-590, 1150-1258` embeds an Android `WebView` (`javaScriptEnabled = false`) loading `#readme-contents` with `baseUrl = listing.currentUrl` and routing same-host/port subresources through `OkHttpClientFactory`. Because the `LazyColumn` README item is unkeyed, search keystrokes that change the number of matching entries rebuild and reload the WebView; `webViewClient` captures stale `baseUrl`/`endpoint` in `factory`; and clicking same-host file links triggers `navigateToDirectory` instead of opening the file viewer. `#anchor` links do nothing when tapped. |
| 9 | **Single-File Endpoint Mode** | **Partial (Preview Broken)** | When `fetchListing` receives non-directory content (single-file miniserve or custom `--index`), it returns `singleFileDetected = true` (`MiniserveClient.kt:121-134`) and renders `SingleFileModeCard` (`BrowserScreen.kt:481-510, 1109-1148`) with `"Preview File"` and `"Download"`. Because root single-file URLs have no filename path segment, `pageTitle` defaults to the server hostname and `singleFileContentType` is never passed to `FileTypeUtils.classifyFile`; `"Preview File"` always opens the binary fallback card and `"Download"` saves under the hostname with no extension. |
| 10 | **File Viewing (Markdown, Code/Text, Image, PDF, Media/Binary)** | **Partial** | `ViewerScreen` (`ViewerScreen.kt:116-889`) and `DocumentSessionCoordinator.openViewer` (`DocumentSessionCoordinator.kt:86-188`) classify files by extension/filename (`FileTypeUtils.kt:62-84`). **Markdown**: fetches `?raw=true` (4 MiB cap—applied only after full allocation when `Content-Length` is omitted—plus NUL-byte check), renders via custom `MarkdownDocumentView` (Rendered / Source tabs; non-lazy `Column` for all blocks; drops `#hashtag` lines, ignores images, non-clickable links, italic raw LaTeX for math). **Code/Text**: fetches `?raw=true`, syntax-highlights up to 150k chars off-thread, supports line numbers, word wrap, Copy All, and Find highlight (Find broken >150k chars). **Image**: Coil async load with 1x–6x pinch-zoom/pan. **PDF**: downloads to `cacheDir/pdf_preview/` (uncapped size, no progress) and renders pages via `SafePdfController` (`PdfRenderer` + `Mutex`, page prev/next, no zoom, aspect ratio distorted on extreme page dimensions). **Media (audio/video)** and **Binary**: no inline player; renders `BinaryOrMediaCard` with Download and external `ACTION_VIEW` URL (no auth/custom TLS). Opening a text, Markdown, or PDF file that is still loading when `ViewerRoute`'s `LaunchedEffect` runs triggers a duplicate HTTP fetch (`DocumentSessionCoordinator.kt:98-105`). |
| 11 | **File Creation & Text Editing** | **Partial (Data-Loss & Corruption Risks)** | Available when `uploadEnabled` via FAB `"New Text / Markdown File"`, entry menu `"Edit Text"`, or Viewer TopBar Edit icon. `EditorScreen` (`EditorScreen.kt:77-558`) uses Compose `BasicTextField(state: TextFieldState)` + `UndoState`, line numbers, symbol bar (with selection wrapping for `{`, `(`, `[`, `"`, `` ` ``), Find/Replace Next & All (case-sensitive, match counts discarded), live Markdown preview, and unsaved-changes discard prompt on Back. Saving uploads UTF-8 bytes + `X-File-Hash` (`SHA256`) via `POST <uploadAction>` (`DocumentSessionCoordinator.kt:384-495`). Multiple data-loss/corruption flaws exist: under default miniserve (`--on-duplicate-files error`), `"Replace"` deletes the server file **before** uploading; device rotation/recreation can wipe unsaved buffers (including after a failed Replace); non-UTF-8 files are silently corrupted to UTF-8 replacement characters; failed loads leave an empty buffer with Save still enabled; slow saves can rebind the editor to the wrong file; Replace after a Save As conflict deletes/overwrites the original file; concurrent remote edits are overwritten without ETag checks; and under `--on-duplicate-files rename`, `ViewerScreen` is prematurely updated while rename matching can bind to unrelated files. |
| 12 | **File Uploads** | **Working (with constraints)** | FAB bottom sheet launches Android `OpenMultipleDocuments(arrayOf("*/*"))` or `PickMultipleVisualMedia(ImageAndVideo)` (`BrowserScreen.kt:215-225, 628-660`). `TransferQueueCoordinator.enqueueUploads` (`TransferQueueCoordinator.kt:141-174, 286-393`) queues items bounded by `Semaphore(3)`, runs Pass 1 SHA-256 + byte-count (non-cancellable, 0% progress), then streams multipart `file_to_upload` with `X-File-Hash` via `MiniserveClient.uploadFile` (60 s read / 120 s write timeout), updating progress every >=100 ms, with Cancel, Cancel All, Retry, and Clear Finished on `TransfersScreen`. Runs only in `viewModelScope` (no `Service`/`WorkManager`), and coroutine cancellation without explicit `cancelTransfer` does not abort the underlying OkHttp `Call`. |
| 13 | **File & Folder Archive Downloads** | **Partial (Broken on API 24–28)** | Triggered from entry menu, Viewer TopBar, Single-File card, or FAB bottom sheet (`.zip`, `.tar.gz`, `.tar` when enabled by server). `TransferQueueCoordinator.launchDownloadJob` (`TransferQueueCoordinator.kt:176-284`) streams via `MiniserveClient.downloadToStream` (5-min read/write timeout, `?download=true` for files, `?download=<type>` for archives) bounded by `Semaphore(3)`. On API 29+, writes via `MediaStore.Downloads` (`IS_PENDING` finalized on success, deleted on error/cancel) to `Downloads/MiniClient/` and offers Open/Share actions. **On API 24–28 (and MediaStore fallback), `DownloadSaver.prepareDownloadTarget` throws an `IllegalArgumentException` inside `FileProvider.getUriForFile`** due to missing `<external-files-path>` in `file_paths.xml`, which `TransferQueueCoordinator` catches (`TransferQueueCoordinator.kt:196-207`) and marks as `FAILED`, failing all downloads. |
| 14 | **Pastebin Capability** | **Unreachable / Display-only** | `MiniserveHtmlParser.kt:201, 222` detects `form#pastebin` (`pastebinEnabled`) and `BrowserScreen.kt:915` renders a `"Pastebin"` chip, but no UI or client method submits pastebin forms (new text files instead use `uploadAction` whenever `uploadEnabled`). |
| 15 | **Settings & Theming** | **Working (minor gaps)** | `SettingsScreen` (`SettingsScreen.kt:47-335`) persists startup behavior (`LAST_OPENED`, `SPECIFIC_ENDPOINT` + pinned server picker, `CONNECT_TAB`), theme (`SYSTEM`, `LIGHT` Squirrel, `DARK` Ayu), default sort column/order (applied on next connect/launch), Folders First (synced live to `BrowserCoordinator`), Word Wrap by Default (applied in `ViewerScreen`, ignored in `EditorScreen`), and Show Line Numbers (applied in both `ViewerScreen` and `EditorScreen`) in DataStore Preferences (`SettingsRepository.kt`). |

### 3.2 Comparison Against Owner's Description
Owner's statement: *"Client app for browsing, viewing, uploading, downloading, and editing content served by miniserve."*

- **Browsing**: Implemented end to end, with material defects in default sort direction (`Z → A`), post-delete UI refresh (never refreshes), search state after server submit, single-file mode, non-prefix subdirectory base URLs, and wasted `DirSize` polling.
- **Viewing**: Implemented for Markdown, code/text, images, and PDFs (with duplicate requests while loading, broken search >150k chars, non-lazy Markdown composition, late chunked 4 MiB checks, uncapped PDF cache downloads, and Markdown parser limitations). Audio/video media files have **no inline viewer** and rely on unauthenticated external `ACTION_VIEW` intents.
- **Uploading**: Implemented with multi-file/photo pickers, SHA-256 integrity headers, bounded concurrency, and cancel/retry, constrained by in-process `viewModelScope` execution, non-cancellable Pass 1 hashing, uncancelled OkHttp calls on scope teardown, and 60 s read timeouts.
- **Downloading**: Implemented for files and folder archives on Android 10+ (API 29+), but **completely broken on Android 7.0–9.0 (API 24–28)** and on MediaStore fallback due to `FileProvider` misconfiguration (`file_paths.xml`).
- **Editing**: Implemented for creating and editing text/Markdown files over `POST /upload`, but has severe data-loss and corruption hazards: non-atomic delete-before-upload on 409 `"Replace"`, lost buffers on device rotation/recreation, silent corruption of non-UTF-8 files, saving empty buffers after failed loads, wrong-file binding on slow saves or Save As conflicts, and no ETag conflict checks.

---

## 4. Structure as Implemented

### 4.1 Components and Responsibilities
- **Entry & Navigation Shell** (`MainActivity.kt`, `ui/navigation/NavRoutes.kt`): Owns `AppContainer` (`by lazy`), sets up `MiniClientTheme`, renders adaptive `NavigationBar`/`NavigationRail`, `SnackbarHost`, and the 6-screen `NavHost`.
- **Composition Root** (`data/AppContainer.kt`): Instantiates `AppDatabase`, `ServerRepository`, `SettingsRepository`, `MiniserveClient`, and a shared `coil.ImageLoader` delegating HTTP calls to `OkHttpClientFactory` based on a `@Volatile` `activeEndpointForImages`.
- **Local Persistence** (`data/local/`):
  - `AppDatabase.kt` / `ServerProfile.kt` / `ServerProfileDao.kt` / `ServerRepository.kt`: Room v1 SQLite database (`miniclient.db`) storing saved server profiles (including plaintext credentials, TLS flag, `lastConnectedAt`, `lastPath`).
  - `SettingsRepository.kt`: Jetpack DataStore Preferences (`miniclient_settings`) storing `UserSettings`.
- **Network & Protocol Layer** (`data/network/`, `data/model/MiniserveModels.kt`):
  - `OkHttpClientFactory.kt`: Shared `ConnectionPool` (10 idle, 5 min) and `Dispatcher` (64 max, 16/host), `ConcurrentHashMap`-cached per-origin/credential/TLS `OkHttpClient` instances, Basic Auth interceptor, trust-all TLS helper, streaming/no-redirect builders, and Coil `ImageLoader` builder.
  - `MiniserveClient.kt`: All HTTP interactions (`checkHealth`, `fetchListing`, `fetchDirSize`, `fetchRawText`, `downloadToStream`, `uploadFile`, `uploadTextContent`, `createDirectory`, `deleteItem`), redirect/error mapping, URL normalization, and SHA-256 hashing.
  - `MiniserveHtmlParser.kt`: Jsoup-based HTML scraper extracting breadcrumbs, entries, symlinks, delete actions, capabilities, `API_ROUTE`, and README HTML.
- **Presentation & State Coordinators** (`ui/viewmodel/`):
  - `MainViewModel.kt`: `AndroidViewModel` wiring `SavedStateHandle`, `AppContainer`, startup routing, settings persistence, and delegating to four plain-Kotlin coordinators sharing `viewModelScope`:
    - `ConnectionCoordinator.kt`: Connect form state, profile edit/delete, endpoint probing, canonical URL resolution, and profile persistence.
    - `BrowserCoordinator.kt`: Current `DirectoryListing`, sort/search/filter state, scroll-position cache, `DirSize` fan-out, 401 retry, `mkdir`, and `rm`.
    - `DocumentSessionCoordinator.kt`: `ViewerUiState` (raw text / PDF cache file) and `EditorUiState` (`TextFieldState`, find/replace, symbol insert, undo/redo, save, 409 conflict, rename detection).
    - `TransferQueueCoordinator.kt`: In-memory transfer list, `Semaphore(3)` concurrency limiter, active `Job`/`Call` registries, `RetrySpec` map, and download/upload execution.
- **UI Screens, Components & Theme** (`ui/screens/`, `ui/components/MarkdownRenderer.kt`, `ui/theme/`): Stateless/local-UI-state Jetpack Compose screens (`ConnectScreen`, `BrowserScreen`, `ViewerScreen`, `EditorScreen`, `TransfersScreen`, `SettingsScreen`), custom block/inline Markdown renderer, and Ayu Dark / Squirrel Light Material 3 theme.
- **Utilities** (`util/`): `DownloadSaver.kt` (ContentResolver metadata, MediaStore/FileProvider download targets, View/Share intents), `FileTypeUtils.kt` (extension classification, language/MIME detection, byte/speed formatting), `SyntaxHighlighter.kt` (regex-based `AnnotatedString` highlighter).

### 4.2 Dependencies Between Components, State Location, and Data Flow
- **Dependency direction**: `MainActivity` -> `MainViewModel` -> Coordinators -> (`MiniserveClient` + `ServerRepository` + `SettingsRepository` + `DownloadSaver`). Screens receive state snapshots and event lambdas from `MainActivity`, with two exceptions where UI layers reach directly into lower layers: `BrowserScreen.kt:1194` (`ReadmePreviewCard`) calls `OkHttpClientFactory.create(active)` directly inside `WebViewClient.shouldInterceptRequest`, and `TransfersScreen.kt:213, 218` calls `DownloadSaver.openUri`/`shareUri` directly.
- **Coordinator coupling**: Coordinators communicate through constructor-injected lambda callbacks wired in `MainViewModel.kt:85-128` (`activeEndpointProvider`, `currentListingProvider`, `onDirectoryMutated`, `onEndpointActivated`, `emitMessage`), avoiding direct coordinator-to-coordinator imports.
- **Where state lives**:
  - **Persisted on disk**: Saved server profiles in Room `miniclient.db` (`ServerProfileDao`); user preferences in DataStore `miniclient_settings`; viewed images in Coil disk cache (`cacheDir/image_cache`); last <=3 viewed PDFs in `cacheDir/pdf_preview/`; completed downloads in `MediaStore.Downloads` (`Downloads/MiniClient/`, API 29+).
  - **Process-death surviving (`SavedStateHandle` + Navigation back stack)**: `active_endpoint_id`, `current_browse_url` (`MainViewModel.kt:46-47`), and typed route arguments (`ViewerRoute`, `EditorRoute`).
  - **In-memory ViewModel scope (lost on process death)**: `activeEndpoint`, `connectState`, `browserState` (including `listing` and `scrollCache`), `viewerState`, `editorState` (including `TextFieldState` unsaved text and undo stack), `transfers` queue and `retrySpecs`.
  - **Process-global singletons**: `AppDatabase.instance`, `OkHttpClientFactory.sharedBaseClient` and `clientCache`, `Context.dataStore`.
  - **Activity-scoped**: `MainActivity.appContainer` (re-created on every configuration change while `MainViewModel` retains the first instance).
- **Data flow**: Unidirectional `StateFlow` emissions (`collectAsStateWithLifecycle` in `MainActivity.kt:125-134`) from coordinators to screens, one-shot `MutableSharedFlow<String>` for snackbars (`MainViewModel.kt:82`), and synchronous Compose snapshot state inside `TextFieldState` for editor text input.

---

## 5. Server Contract

Checked against **local fork `miniserve` `0.35.0-azraftaohid.5`** (commit `12d6395`) and **upstream `svenstaro/miniserve` `v0.35.0` / `upstream/master`** (commit `68b6f06`).

| # | App Assumption | App Evidence | Miniserve Evidence | Holds? | Version / Flag Dependence |
| :-: | :--- | :--- | :--- | :--- | :--- |
| 1 | `GET <base>/__miniserve_internal/healthcheck` or `/__miniserve_internal/healthcheck` returns 2xx without auth | `MiniserveClient.kt:48-65` | `src/main.rs:258,535-537`; `src/config.rs:255-269`; `tests/serve_request.rs:149-169` | **Holds** | Both versions; covers default, `--route-prefix`, `--random-route`, `--auth`. |
| 2 | Directory listing HTML matches `table thead th.name` or (`div.title-search-box` without `.code-viewer`/`.markdown-viewer`) | `MiniserveClient.kt:106-114`; `MiniserveHtmlParser.kt:21-25` | `src/renderer.rs:117-205,360-405` | **Holds (standard dirs)** | Fails/misclassifies as single-file when `--index`/`--spa` serves a custom HTML file; returns 404 under `--disable-indexing`. |
| 3 | Directory table uses `tr.entry-type-directory` / `entry-type-file`, `a.root`, `a.symlink`/`a.directory`/`a.file`, `td.size-cell`, `td.date-cell` (`span`, `span.history`), `td.actions-cell form.rm_form` | `MiniserveHtmlParser.kt:55-126` | `src/renderer.rs:189-215,780-845` | **Holds** | Both versions. Symlink targets only present with `--show-symlink-info`; hidden items only with `-H`; symlinks omitted with `-P`. |
| 4 | Breadcrumbs live in `h1.title` (`a` for ancestors, `span` for current dir); `isRoot` = no `a.root` and `breadcrumbs.size <= 1` | `MiniserveHtmlParser.kt:132,148-182` | `src/listing.rs:254-298`; `src/renderer.rs:118-131` | **Holds** | Both versions, including `--title`, `--route-prefix`, `--random-route`. |
| 5 | `?sort=name&order=asc` sorts entries A → Z, and `asc`/`desc` mean ascending/descending for all columns | `SettingsRepository.kt:32-33`; `MiniserveClient.kt:86-89` | `src/listing.rs:429-451`; `src/args.rs:179-189`; `tests/navigation.rs:195-204` | **Does NOT hold for `Name`** | **Both versions**: `Name` sorts A→Z and `order=asc` executes `entries.reverse()`, producing **Z → A**. `Size` and `Date` sort descending first, so `order=asc` yields smallest/oldest first. |
| 6 | `?search=<q>` filters entries on the server | `MiniserveClient.kt:90-92`; `BrowserCoordinator.kt:239-245` | `src/listing.rs:301-306`; `tests/serve_request.rs:48-81` | **Holds (single-dir only)** | Both versions. Case-insensitive substring match on current directory only (not recursive). |
| 7 | Presence of `const API_ROUTE = '...'` in `<script>` indicates `--directory-size` is enabled | `MiniserveHtmlParser.kt:210-217`; `BrowserScreen.kt:914` | `src/renderer.rs:944`; `src/main.rs:547-599` | **Does NOT hold** | **Both versions** always emit `API_ROUTE` in `page_header()`. When `--directory-size` is off, `POST` returns `200 OK` with `"-"` (`src/main.rs:595`). |
| 8 | `POST <API_ROUTE>` with JSON `{"DirSize": "<encodedPath>"}` returns size string or `"-"` | `MiniserveClient.kt:143-163`; `BrowserCoordinator.kt:405-413` | `src/main.rs:259,540-599`; `tests/api.rs:12-38` | **Version-dependent** | Works on both without prefix and on fork `0.35.0-azraftaohid.5` with `--route-prefix`. On **upstream `v0.35.0`** with `--route-prefix`, `api()` does not strip `route_prefix` and `recursive_dir_size` returns `InvalidPathError` (HTTP 400; `v0.35.0:src/file_op.rs:97`). |
| 9 | Capability forms: `form#file_submit`, `input#file-input[accept]`, `form#mkdir`, `form#pastebin`, `th.actions`, `div.tool[data-tool=download] a` | `MiniserveHtmlParser.kt:188-235` | `src/renderer.rs:141-193,634-649` | **Holds** | Both versions; gated by `-u`, `-m`/`-M`, `-U`, `--pastebin`, `-R`, `-r`/`-g`/`-z`, and fork path filters (`--exclude`/`--include`/`--ignore-file`). |
| 10 | `GET <fileUrl>?raw=true` returns raw text content | `MiniserveClient.kt:166-210` | Fork `src/viewers.rs:508-515`; upstream `actix_files::NamedFile` | **Holds** | **Necessary** on fork `0.35.0-azraftaohid.5` with `--viewers`/`--render-markdown`/`--render-text`; ignored harmlessly on regular files in upstream `v0.35.0`. (On directories, returns raw HTML listing.) |
| 11 | `GET <fileUrl>?download=true` returns file bytes; `GET <dirUrl>?download=zip\|tar_gz\|tar` streams folder archive | `MiniserveClient.kt:215-268` | Fork `src/viewers.rs:499-506`; `src/listing.rs:47,458-490`; `src/archive.rs:37-49` | **Holds** | `?download=true` is **necessary** on fork with `--viewers` and ignored on regular files in upstream `v0.35.0`. Archives require `-z`/`-g`/`-r` and ignore `?search=`. |
| 12 | `POST <uploadAction>` multipart `file_to_upload` + `X-File-Hash` / `X-File-Hash-Function: SHA256` returns `303 See Other` (or `409` on duplicate) | `MiniserveClient.kt:270-338,402-435` | `src/file_op.rs:155-182,285-315,593-647`; `tests/upload_files.rs` | **Holds** | Both versions (requires `-u`). Duplicate behavior depends on `--on-duplicate-files` (`error` default -> 409; `overwrite` -> 303; `rename` -> 303 with no renamed-filename header). Hidden names fail 400 without `-H`. |
| 13 | `POST <mkdirAction>` multipart `mkdir=<name>` returns `303 See Other` | `MiniserveClient.kt:358-381` | `src/file_op.rs:394-478`; `tests/create_directories.rs` | **Holds** | Both versions (requires `-u` + `-U`/`--mkdir`). |
| 14 | `POST <rmAction>` (empty body) deletes target and returns `303 See Other`; `rmAction` `path` query param matches current directory | `MiniserveClient.kt:383-400`; `BrowserCoordinator.kt:207-216,450` | `src/file_op.rs:654-748`; `src/renderer.rs:748-757` | **HTTP holds; path assumption FAILS** | Both versions (requires `-R`). `rmAction` `path` is the **deleted entry's path** (e.g. `/docs/a.txt`), never the parent directory (`/docs`). |
| 15 | Mutation error response bodies are short human-readable plain text | `MiniserveClient.kt:430-431` | `src/errors.rs:132-181` (path check `:139`) | **Partially FAILS** | **Both versions**: `error_page_middleware` skips HTML wrapping ONLY for exact path `"/upload"`. Every `/rm` error and every `/<prefix>/upload` error (`--route-prefix`/`--random-route`) returns a full HTML+JS page. |
| 16 | HTTP Basic Auth uses `Credentials.basic(user, pass)` (ISO-8859-1) | `OkHttpClientFactory.kt:118` | `src/auth.rs:78-97`; `actix-web-httpauth` `0.8.3` `basic.rs:63` | **Holds for ASCII only** | Both versions (`--auth`/`--auth-file`). `actix-web-httpauth` requires valid UTF-8 (`str::from_utf8`): non-ASCII characters inside ISO-8859-1 (e.g., `é`, `ü`) are sent as single bytes that fail UTF-8 decoding, and characters outside ISO-8859-1 become `?`. |
| 17 | Single-file endpoint filename can be read from the last URL path segment | `MiniserveClient.kt:122-123` | `src/main.rs:483`; `src/listing.rs:160-166`; `src/viewers.rs:396-412` | **Does NOT hold** | Both versions serve single files at `/` (or `/<prefix>`), so `pathSegments.lastOrNull()` lacks the filename; filename is only in `Content-Disposition` (or fork viewer breadcrumb `h1.title span`). |
| 18 | `div#readme` (`#readme-filename`, `#readme-contents`) provides sanitized README HTML | `MiniserveHtmlParser.kt:127-129` | Fork `src/listing.rs:397-410`, `src/renderer.rs:225-228`; upstream `v0.35.0:src/listing.rs:331-348` | **Holds for `.md`; version-dependent for plain READMEs** | Both versions render `.md` with `unsafe = false` (fork adds MathML + Syntect). For non-`.md` README files (`README`, `README.txt`), fork HTML-escapes via Maud (`pre { (text) }`), whereas upstream `v0.35.0` interpolates raw text into `<pre>{}</pre>` unescaped. |

---

## 6. Evaluation

Evaluation areas are derived from the app's actual architecture and behavior in Sections 2–5.

### 6.1 Protocol Fidelity & Server Compatibility

**What is sound**
- `MiniserveHtmlParser.kt` cleanly parses standard miniserve listings, symlinks (handling both nested and HTML5-repaired sibling `<a>` elements), breadcrumbs, archive links, and `+`-preserving RFC 3986 paths (`MiniserveHtmlParser.kt:239-253`, verified by `MiniserveProtocolTest.kt:141-168`).
- `MiniserveClient.kt` sends `?raw=true` on text reads and `?download=true` on file downloads, ensuring compatibility with both upstream `v0.35.0` and the `0.35.0-azraftaohid.5` fork's `--viewers` middleware, and stops at `303 See Other` on POST mutations to avoid discarding a duplicate directory HTML fetch.
- `checkHealth` probes both `<base>/__miniserve_internal/healthcheck` and `/__miniserve_internal/healthcheck`, covering `--route-prefix` and `--random-route` (`MiniserveClient.kt:48-65`).

**Problems**

- **`PROT-01` [High | Verified] Default directory sort is inverted (`Z → A`) and "Name" sort labels are backwards**
  - **Evidence**: `SettingsRepository.kt:32-33` and `BrowserCoordinator.kt:43-44` default to `SortMethod.NAME` and `SortOrder.ASC`; `MiniserveClient.kt:86-89` always appends `?sort=name&order=asc`; `BrowserScreen.kt:512-525` preserves server entry order within folders/files. In `miniserve` (both `v0.35.0` and `0.35.0-azraftaohid.5`), `src/listing.rs:429-451` sorts `Name` A→Z (`:430-432`) and then calls `entries.reverse()` whenever `order == Asc` (`:449-451`; verified by `miniserve:tests/navigation.rs:195-204`).
  - **Consequence**: Every directory opens sorted reverse-alphabetically (`Z → A`) by default, and selecting `"Name (Ascending)"` displays `Z → A` while `"Name (Descending)"` displays `A → Z`.

- **`PROT-02` [High | Verified] Deleting any file or folder never refreshes the directory listing**
  - **Evidence**: `BrowserCoordinator.kt:439-455` executes `client.deleteItem(endpoint, rmAction)` and calls `onDirectoryMutated(rmAction)`. `BrowserCoordinator.kt:207-216` (`matchesCurrentDirectory`) compares `parsedAction.queryParameter("path")` against `listing.relativePath`. Per `miniserve:src/renderer.rs:748-757`, `rmAction`'s `path` parameter is the deleted entry's path (e.g., `/docs/notes.md`), whereas `listing.relativePath` is the parent directory (`/docs`), so equality is always `false`.
  - **Consequence**: After every deletion, the snackbar confirms `"Deleted ..."` while the deleted file or folder remains listed in `BrowserScreen` until the user manually refreshes; tapping the stale row returns HTTP 404.

- **`PROT-03` [High | Verified] `301`/`302` redirects during POST mutations convert to `GET` and report false success (and `307`/`308` to `2xx` are also accepted)**
  - **Evidence**: `MiniserveClient.kt:402-435` (`executeMutationStoppingAtSeeOther`) intercepts `301`/`302` on `POST` (`/upload`, `/rm`), calls `nextBuilder.get()` (`MiniserveClient.kt:420-423`), and treats any `2xx` response (`resp.code == 303 || resp.isSuccessful` at `MiniserveClient.kt:414`) as mutation success—including after `307`/`308` redirects.
  - **Consequence**: Behind a reverse proxy or SSO gateway that redirects a `POST` with `301`/`302` to a route returning `2xx` (for example, an expired session redirected to a `200 OK` login page or directory listing), MiniClient reports upload, save, folder creation, or deletion as succeeded without performing the mutation—and `DocumentSessionCoordinator.kt:427-439` clears the editor's unsaved-changes flag. (A `301`/`302` normalizing a path onto a POST-only route such as miniserve's `/upload` fails safely because `GET /upload` returns an error.) A `307`/`308` redirect to a non-mutation endpoint returning `2xx` is likewise reported as success.

- **`PROT-04` [Medium | Verified] Single-file endpoints cannot be previewed and download under the server hostname**
  - **Evidence**: `MiniserveClient.kt:121-134` sets `pageTitle` to `pathSegments.lastOrNull()?.ifBlank { null } ?: response.request.url.host` (yielding e.g. `192.168.1.10` for `miniserve report.pdf` served at `/`) and stores `singleFileContentType` (`MiniserveModels.kt:82`), which is never read anywhere (verified by searching `app/src/`). `BrowserScreen.kt:487-508` passes `listing.pageTitle` as `fileName` to `onOpenEntryViewer` and `onDownloadEntry`; `DocumentSessionCoordinator.kt:111` calls `FileTypeUtils.classifyFile(fileName)` without `contentTypeHint`.
  - **Consequence**: For any single-file miniserve server at `/` (or non-extension `--route-prefix`), `"Preview File"` always renders the `"Binary file preview is not supported inline"` fallback card regardless of actual file type, and `"Download"` saves the file named after the server host with MIME `application/octet-stream`. Custom `--index` directories are also mislabeled as `"Single-File Endpoint"`.

- **`PROT-05` [Medium | Verified] Raw HTML+JS error pages are displayed verbatim on `/rm` errors and prefixed upload/mkdir errors**
  - **Evidence**: `MiniserveClient.kt:430-431` passes raw `resp.body?.string()` directly into `mapHttpError(...)`, which flows into `EditorUiState.conflictMessage`/`errorMessage` (`EditorScreen.kt:471`), `TransferItem.errorMessage` (`TransferQueueCoordinator.kt:382`), and snackbars (`BrowserCoordinator.kt:434, 452`). In `miniserve:src/errors.rs:132-181`, `error_page_middleware` converts plain-text errors to full HTML documents (including `<head>` and inline `<script>` blocks) for every route whose path is not literally `"/upload"` (`src/errors.rs:139`).
  - **Consequence**: Every failed delete (`POST /rm`) and every failed upload/mkdir/save (including `409 Conflict` in the Editor) on servers using `--route-prefix` or `--random-route` dumps ~1.5 KB of raw HTML and JavaScript into user dialogs, error banners, and snackbars.

- **`PROT-06` [Medium | Verified] Server-side search desynchronizes directory listing when query text is edited or cleared via keyboard**
  - **Evidence**: `BrowserCoordinator.kt:239-245` sets `serverSearchActive = true` and overwrites `listing` with the server-filtered subset; `BrowserCoordinator.kt:235-237` (`updateSearchQuery`) updates `searchQuery` without resetting `serverSearchActive`; `BrowserScreen.kt:424-431` hides the `X` Clear icon when `searchQuery.isBlank()`; `BrowserScreen.kt:513` disables client-side filtering whenever `serverSearchActive` is `true`.
  - **Consequence**: After submitting a search with `"Go"`, typing further characters no longer filters locally, and backspacing the query to empty leaves the directory truncated to the previous search results with the `X` Clear button gone.

- **`PROT-07` [Medium | Verified] `DirSize` badge is always displayed and fires up to 40 unnecessary POST requests per folder**
  - **Evidence**: `MiniserveHtmlParser.kt:210-217` treats `const API_ROUTE = '...'` as enabling `dirSizeApiRoute`; `BrowserScreen.kt:914` shows the `"DirSize"` chip whenever `dirSizeApiRoute` is non-blank; `BrowserCoordinator.kt:395-417` fires up to 40 `POST` requests per directory visit. In `miniserve:src/renderer.rs:944`, `API_ROUTE` is emitted unconditionally even when `--directory-size` is disabled (`src/main.rs:595` returns `"-"`).
  - **Consequence**: Users are shown a `"DirSize"` capability badge on servers where directory sizes are disabled, and every directory navigation with subfolders generates up to 40 wasted HTTP POST round-trips.

- **`PROT-08` [Medium | Verified] Connecting directly to a non-prefix subdirectory URL corrupts `relativePath` and suppresses post-mutation refresh**
  - **Evidence**: `MiniserveHtmlParser.kt:239-253` (`extractRelativePath`) strips `baseUrl`'s path whenever `cleanPrefix.isNotEmpty() && path.startsWith(cleanPrefix)`. If the user connects to `http://host:8080/sub/dir` on a server without `--route-prefix`, `listing.relativePath` becomes `"/"`, while miniserve's `uploadAction`/`mkdirAction` carry `?path=/sub/dir`. `BrowserCoordinator.kt:207-216` compares `"/sub/dir" == "/"` (`false`).
  - **Consequence**: Uploading files or creating folders when connected via a subdirectory URL succeeds on the server without refreshing the browser list, and the header path displays `/` instead of `/sub/dir`.

- **`PROT-10` [Medium | Verified] Valid credentials fail with `401` when a server redirects `http://` to `https://`**
  - **Evidence**: `OkHttpClientFactory.kt:119-131` attaches Basic Auth inside an application interceptor (`addInterceptor`). In OkHttp `4.12.0` (`RetryAndFollowUpInterceptor.kt:326-328`), automatic redirects strip the `Authorization` header whenever `!userResponse.request.url.canReuseConnectionFor(url)` (which includes scheme changes from `http` to `https`), and application interceptors do not run again on the redirected request. Because `MiniserveClient.normalizeEndpointUrl` (`MiniserveClient.kt:454-470`) prepends `http://` whenever the user omits a scheme, connecting to a hostname behind an HTTP-to-HTTPS redirecting proxy triggers this path even though `OkHttpClientFactory.kt:125` has an explicit HTTP→HTTPS upgrade rule.
  - **Consequence**: Users who enter valid Basic Auth credentials against an HTTP endpoint that redirects to HTTPS (or who omit `https://` when typing the server address) receive `401 Unauthorized` and cannot connect unless they explicitly type `https://`.

- **`PROT-09` [Low | Verified] Non-ASCII Basic Auth credentials fail because OkHttp encodes them as ISO-8859-1**
  - **Evidence**: `OkHttpClientFactory.kt:118` calls `Credentials.basic(key.username, key.password)` without passing `Charsets.UTF_8` (OkHttp `4.12.0` `Credentials.kt` defaults to `ISO_8859_1`), whereas `miniserve`'s `actix-web-httpauth` `0.8.3` (`basic.rs:63`) decodes Basic Auth strictly via `str::from_utf8(&decoded)?`.
  - **Consequence**: All non-ASCII characters in usernames or passwords fail authentication: characters inside ISO-8859-1 (such as `é` or `ü`) are sent as single bytes (`0xE9`, `0xFC`) that fail UTF-8 validation on the server, and characters outside ISO-8859-1 are encoded as `?` and rejected.

---

### 6.2 Editing & Data Integrity

**What is sound**
- `EditorScreen.kt` uses Compose Foundation `TextFieldState` and `UndoState` (`EditorScreen.kt:109, 396`) with fresh instances and cleared undo history per opened file (`DocumentSessionCoordinator.kt:220-265`), avoiding async `StateFlow<TextFieldValue>` IME desynchronization.
- Leaving the editor via TopBar Back or system Back with unsaved changes opens a discard confirmation dialog (`EditorScreen.kt:107-121, 440-463`). (This does not protect against Activity recreation—see `EDIT-05`.)

**Problems**

- **`EDIT-01` [Critical | Verified] Non-atomic "Replace" on 409 Conflict permanently deletes the server file before upload succeeds**
  - **Evidence**: `DocumentSessionCoordinator.kt:405-420` executes `client.deleteItem(endpoint, state.rmAction)` and only afterward invokes `client.uploadTextContent(...)`. `miniserve:src/args.rs:309-315` defaults `--on-duplicate-files` to `error`, so every save of an existing file triggers `409 Conflict` unless the server overrides that flag. `EditorScreen.kt:466-510` exposes `"Replace"` whenever `rmAction != null`, without persisting a local backup of the editor buffer.
  - **Consequence**: Under default `miniserve -u -R`, if the upload fails after deletion succeeds (network drop, timeout, server 403 upload restriction, disk full, or OS process kill while retrying), the original file on the server is permanently destroyed and unrecoverable. While the edited text remains in memory for retry, rotating the device after a failed Replace also wipes the in-memory copy (`EDIT-05`), destroying both copies. On servers without `-R`, in-place saving of existing files is impossible (only `"Save As"` works).

- **`EDIT-05` [High | Verified] Rotating the device or triggering a configuration change can erase unsaved editor text**
  - **Evidence**: `AndroidManifest.xml:18-29` declares no `android:configChanges` on `MainActivity`, so screen rotation, split-screen resize, or system theme change recreates the Activity and reruns `LaunchedEffect(route) { viewModel.ensureEditorLoaded(route) }` (`MainActivity.kt:424-426`). `DocumentSessionCoordinator.openEditor` (`DocumentSessionCoordinator.kt:207-216`) preserves the live buffer only when `current.fileUrl == fileUrl && current.fileName == fileName && current.uploadAction == uploadAction && current.isNewFile == isNewFile` still match the original `EditorRoute` arguments.
  - **Consequence**: Repeating `ensureEditorLoaded` on Activity recreation wipes the unsaved editor buffer in at least three routine scenarios: (1) a new file renamed from the default `"notes.md"` (`current.fileName != route.fileName`), (2) a new file saved once (`current.isNewFile` becomes `false` at `:432`) and then edited further, and (3) an existing file whose `"Replace"` deleted the original (`isNewFile` set to `true` at `:410`) and then failed to upload—destroying the only remaining copy when combined with `EDIT-01`.

- **`EDIT-06` [High | Verified] Editing a non-UTF-8 file silently corrupts its contents**
  - **Evidence**: `MiniserveClient.fetchRawText` (`MiniserveClient.kt:202`) unconditionally decodes response bytes as UTF-8 (`bytes.toString(Charsets.UTF_8)`), ignoring any `charset` in the `Content-Type` header, and `uploadTextContent` (`MiniserveClient.kt:344`) always encodes as UTF-8 (`content.toByteArray(Charsets.UTF_8)`). No encoding warning is surfaced.
  - **Consequence**: Opening and saving a Latin-1 / ISO-8859-1 or Windows-1252 text file replaces non-UTF-8 bytes (e.g., `é` = `0xE9`) with UTF-8 replacement characters (`U+FFFD` / `EF BF BD`), silently corrupting the server file.

- **`EDIT-02` [Medium | Verified] Misleading viewer state under `--on-duplicate-files rename` and overly broad rename matching**
  - **Evidence**: `DocumentSessionCoordinator.kt:442-450` overwrites `_viewerState.rawText` and sets `loadedEditVersion = nextEditVersion` for the original `fileUrl` immediately after `uploadTextContent` returns `303`, before `onDirectoryMutated` (`DocumentSessionCoordinator.kt:453-477`) detects whether miniserve renamed the upload to `file-1.ext`. When a rename is detected (`:457-466`), `_viewerState` is not reverted or invalidated, so returning to `ViewerScreen` skips reload (`DocumentSessionCoordinator.kt:98-105`). Furthermore, rename matching (`:453-466`) accepts *any* newly appearing directory entry whose name starts with `targetName.substringBeforeLast('.', targetName)`—not only leading-dot names (where `stem == ""`) but also ordinary stems (e.g., an unrelated `report-final.txt` appearing while saving `report.txt`).
  - **Consequence**: After saving edits on a `--on-duplicate-files rename` server and navigating back, `ViewerScreen` displays the new edited content under the original filename even though the original server file was never modified. And if any unrelated file sharing the saved file's stem appears concurrently in the directory, the editor silently switches its `fileName`, `fileUrl`, and `rmAction` to that unrelated file.

- **`EDIT-03` [Medium | Verified] Unsaved editor edits are lost on Android process death (and on configuration changes per `EDIT-05`)**
  - **Evidence**: `EditorUiState.textFieldState` is held only in `DocumentSessionCoordinator`'s in-memory `MutableStateFlow` (`DocumentSessionCoordinator.kt:49, 80`). On process death restoration, `MainActivity.kt:424-426` -> `MainViewModel.ensureEditorLoaded` (`MainViewModel.kt:254-262`) re-fetches the remote file from the server (or creates a blank `TextFieldState("")` for new files).
  - **Consequence**: If Android reclaims the backgrounded app process while the user is editing a file or switching apps to copy text (or on Activity recreation in the cases of `EDIT-05`), all unsaved edits are silently discarded.

- **`EDIT-07` [Medium | Verified] A failed editor load leaves an empty buffer that can still be saved over the remote file**
  - **Evidence**: When `openEditor` (`DocumentSessionCoordinator.kt:241-277`) fails to fetch an existing file (server error, dropped connection, binary file rejected for NUL bytes, or file >4 MiB), the `catch` block (`:270-277`) sets `isLoading = false` and `errorMessage`, leaving `textFieldState = TextFieldState("")` while retaining the real `fileName`, `uploadAction`, and `rmAction`. `EditorScreen.kt:197-199` enables the `"Save"` button whenever `!state.isSaving && !state.isLoading`.
  - **Consequence**: Tapping `"Save"` after a failed load uploads 0 bytes under the real filename: on an `--on-duplicate-files overwrite` server, the remote file is immediately wiped to 0 bytes; on a default server, it triggers `409 Conflict`, whose `"Replace"` action (offered when delete is enabled) deletes the original and uploads 0 bytes.

- **`EDIT-08` [Medium | Verified] A slow save can attach the editor to the wrong file**
  - **Evidence**: `DocumentSessionCoordinator.saveEditor` (`DocumentSessionCoordinator.kt:384-495`) launches an untracked coroutine and updates `_editorState` unconditionally upon completion (`:427-439`) and inside the `onDirectoryMutated` callback (`:453-477`) without checking whether the open document session has changed.
  - **Consequence**: If file `a.txt` is saving slowly and the user navigates back and opens `b.txt`, completing `a.txt`'s save overwrites `fileName`, `fileUrl`, and `rmAction` on `_editorState` with `a.txt`'s metadata while leaving `b.txt`'s `textFieldState` on screen; the next save uploads `b.txt`'s contents to `a.txt`.

- **`EDIT-09` [Medium | Verified] `"Replace"` after a `"Save As"` conflict acts on the original file instead of the new name**
  - **Evidence**: `MainActivity.kt:438-439` wires `onResolveConflictOverwrite` to `saveEditor(replaceExistingViaDelete = true)` (omitting any `overrideFileName`) and `onResolveConflictSaveAs` to `saveEditor(overrideFileName = newName)`. When `"Save As"` with `"b.txt"` hits `409 Conflict` (`DocumentSessionCoordinator.kt:387, 479-484`), `state.fileName` and `state.rmAction` still point to the original file (`"a.txt"`).
  - **Consequence**: Choosing `"Replace"` in the conflict dialog shown for `"b.txt"` deletes `"a.txt"` (`state.rmAction`) and uploads to `"a.txt"` (`state.fileName`) instead of replacing `"b.txt"`.

- **`EDIT-04` [Low | Verified] Editor Find/Replace discards match counts, is case-sensitive, and ignores `"Word Wrap by Default"`**
  - **Evidence**: `EditorScreen.kt:288-301` invokes `onReplaceNext` (`Boolean`) and `onReplaceAll` (`Int`) without using their return values; `DocumentSessionCoordinator.kt:321-366` performs case-sensitive `indexOf`/`replace` (contrasting with `SyntaxHighlighter.kt:129` `ignoreCase = true`); `EditorScreen.kt:396-419` never reads `settings.wordWrapInViewer` despite `SettingsScreen.kt:272-286` placing `"Word Wrap by Default"` under `"Viewer & Editor"`.
  - **Consequence**: Users receive zero feedback when Find/Replace finds 0 matches or replaces N occurrences, and toggling Word Wrap in Settings has no effect in the editor.

- **`EDIT-10` [Low | Verified] Concurrent remote edits are overwritten without warning**
  - **Evidence**: `MiniserveClient.fetchRawText` captures `ETag` (`MiniserveClient.kt:205`) in `RawTextResult`, but `DocumentSessionCoordinator` never stores, compares, or sends it before saving.
  - **Consequence**: If another user or process modifies the file on the server while it is open in the editor, saving (on an `--on-duplicate-files overwrite` server or via `"Replace"`) silently overwrites the newer remote version without warning.

---

### 6.3 Transfers & Device Storage

**What is sound**
- `TransferQueueCoordinator.kt` bounds concurrent transfers with `Semaphore(3)`, streams via 16 KiB buffers without loading full files into RAM, throttles UI updates monotonically (`>= 100 ms` via `TimeSource.Monotonic`), uses `ConcurrentHashMap.remove(id, call)` / `remove(id, job)` on completion, and creates/aborts `MediaStore.Downloads` pending entries inside the semaphore permit (`TransferQueueCoordinator.kt:191-265`).

**Problems**

- **`XFER-01` [High | Inferred] All downloads fail unconditionally on Android 7.0–9.0 (API 24–28) and on MediaStore fallback**
  - **Evidence**: `app/build.gradle.kts:18` declares `minSdk = 24`. On `Build.VERSION.SDK_INT < Build.VERSION_CODES.Q` (API 24–28) or whenever `resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ...)` returns `null` on API 29+, `DownloadSaver.kt:90-97` places the destination file in `context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)/MiniClient` and calls `FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", destFile)`. However, `app/src/main/res/xml/file_paths.xml:1-5` declares only `<cache-path>` and `<files-path>`, omitting `<external-files-path>`. AndroidX `core` `1.18.0` `FileProvider` throws `IllegalArgumentException` when no configured root matches; `TransferQueueCoordinator.kt:196-207` catches it and marks the transfer `FAILED`.
  - **Why Inferred / What would confirm**: The code/XML mismatch and AndroidX `FileProvider` throw behavior are directly observed; confirming end-to-end runtime behavior requires running a download on an API 24–28 emulator or a Robolectric test at `sdk = [28]` on an x86_64 host.
  - **Consequence**: Every single-file and folder-archive download fails immediately on all supported Android 7.0–9.0 devices and on any API 29+ device where `MediaStore.Downloads.insert` returns `null`.

- **`XFER-02` [Medium | Verified] In-process-only transfers, non-cancellable Pass 1 upload hashing, and short upload read timeout**
  - **Evidence**: `TransferQueueCoordinator.kt:186, 296` launch transfers directly on `viewModelScope` with no Android `Service` or `WorkManager` declared in `AndroidManifest.xml` or `app/build.gradle.kts`. `TransferQueueCoordinator.kt:306-308` calls `MiniserveClient.sha256AndSize` (`MiniserveClient.kt:495-509`), which loops synchronously over `input.read(buffer)` without checking coroutine cancellation (`ensureActive()`). `MiniserveClient.kt:281` executes `uploadFile` using `createNoRedirect` (`OkHttpClientFactory.kt:43-44, 75-79`, inheriting `readTimeout = 60s`, `writeTimeout = 120s`) rather than `createForStreaming` (5 min). Note: `miniserve` updates its SHA-256 hasher incrementally while receiving upload chunks (`miniserve:src/file_op.rs:244-255`), so post-upload waits come from cross-filesystem copies (`src/file_op.rs:312-324`) or slow disk flushes rather than hashing.
  - **Consequence**: Backgrounding the app during large transfers exposes them to silent termination by Android with loss of queue history; cancelling a large upload during Pass 1 SHA-256 hashing cannot abort until the full file is read from storage (with progress frozen at 0%); and uploads where the server spends >60 s copying across filesystems or flushing to slow storage time out.

- **`XFER-03` [Low | Verified] Launch/registration race on transfer map, wrong archive MIME in MediaStore, and ignored `uploadAcceptMime`**
  - **Evidence**: `TransferQueueCoordinator.kt:186, 283` and `296, 392` assign `activeJobs[id] = job` after `scope.launch(Dispatchers.IO)` begins executing; if the coroutine throws before `activeJobs[id] = job` runs on the caller thread, `activeJobs[id] == myJob` (`:262, 266, 371, 375`) evaluates to `false` and skips updating `FAILED` status. `TransferQueueCoordinator.kt:122, 133` hardcodes `"application/octet-stream"` when registering archive downloads in `MediaStore.Downloads` (`DownloadSaver.kt:63`). `BrowserScreen.kt:640` always launches `multipleDocsLauncher.launch(arrayOf("*/*"))`, ignoring `listing.capabilities.uploadAcceptMime` (`BrowserScreen.kt:632`).
  - **Consequence**: Under rare fast-failure scheduling, a failed transfer can remain stuck in `ACTIVE`/`QUEUED`; archive files appear with generic MIME in Android's Downloads app; and server `-m`/`-M` media-type hints do not filter the system document picker.

- **`XFER-04` [Low | Verified] Cancelling a coroutine does not cancel its underlying blocking OkHttp call**
  - **Evidence**: `MiniserveClient` executes blocking `call.execute()` inside `withContext(Dispatchers.IO)` across `fetchListing` (`:103`), `fetchRawText` (`:182`), `uploadFile` (`:322-329`), `createDirectory` (`:375`), and `deleteItem` (`:394`) without registering coroutine cancellation (`suspendCancellableCoroutine` / `invokeOnCancellation { call.cancel() }`). Explicit user cancellation via `TransferQueueCoordinator.cancelTransfer` (`:395-399`) does cancel `activeCalls`, and `downloadToStream` checks `coroutineContext.ensureActive()` between read chunks (`:250`), but cancelling a coroutine job directly (e.g., `viewerLoadJob?.cancel()`, `directoryLoadJob?.cancel()`, or `viewModelScope` teardown) does not stop in-flight HTTP calls.
  - **Consequence**: Cancelled uploads and fetches continue transferring data until the network call finishes or times out, wasting bandwidth/threads and allowing a scope-cancelled upload to complete on the server.

---

### 6.4 Viewing, Rendering & Lifecycle State

**What is sound**
- `ViewerScreen.kt:412-440` and `MarkdownRenderer.kt:244-248, 322-331` offload syntax highlighting and Markdown *block* parsing to `Dispatchers.Default` via `produceState`. (Inline Markdown formatting via `formatInlineMarkdown` runs synchronously during composition at `MarkdownRenderer.kt:266, 280, 310, 406, 426, 448, 468`.)
- `SafePdfController` (`ViewerScreen.kt:684-734`) serializes `PdfRenderer` open, page render, and close behind a `Mutex`, preventing native `libpdfium` close-during-render crashes, and avoids unsafe `Bitmap.recycle()`.
- Line-number gutters are wrapped in `DisableSelection` (`ViewerScreen.kt:518, 557`, `EditorScreen.kt:351`).

**Problems**

- **`VIEW-01` [Medium | Verified] In-flight text, Markdown, and PDF loads are duplicated on Viewer/Editor open**
  - **Evidence**: Clicking a file in `BrowserScreen` (`MainActivity.kt:299-358`) or Edit in `ViewerScreen` (`MainActivity.kt:391-409`) calls `viewModel.openViewer`/`openEditor` (`forceReload = true`, setting `isLoading = true` and launching HTTP fetch #1) and then navigates to `ViewerRoute`/`EditorRoute`. Immediately on composition, `LaunchedEffect` (`MainActivity.kt:380-382, 424-426`) calls `ensureViewerLoaded`/`ensureEditorLoaded` (`forceReload = false`). Because the short-circuit guards in `DocumentSessionCoordinator.kt:98-105` and `:207-216` require `!current.isLoading`, any text, Markdown, or PDF file still loading when `LaunchedEffect` runs fails the guard, cancels the first coroutine, and starts a second identical HTTP request. (Images, media, and binary files set `isLoading = false` synchronously and send no duplicate request; text files that complete before `LaunchedEffect` runs also send only one request.)
  - **Consequence**: Slow text, Markdown, and PDF opens send two identical HTTP requests. For text/Markdown files, cancelling the first coroutine does *not* abort the underlying blocking OkHttp call (`XFER-04`), so both requests run to completion; for PDFs, `downloadToStream` stops via `ensureActive()` and leaves an orphaned 0-byte or partial file in `cacheDir/pdf_preview/` (`DocumentSessionCoordinator.kt:156-163`).

- **`VIEW-02` [Medium | Verified] `ReadmePreviewCard` WebView rebuilds on match-count changes during search, retains stale `WebViewClient` closures, and misroutes file links**
  - **Evidence**: `BrowserScreen.kt:581-590` places `ReadmePreviewCard` in a `LazyColumn` `item` without a key; `BrowserScreen.kt:1179-1232` constructs `webViewClient` only inside `AndroidView.factory`, permanently capturing initial `endpoint`, `baseUrl`, and `onNavigateToUrl`; `shouldOverrideUrlLoading` (`:1209-1230`) routes all same-host/port links (including links to files) to `onNavigateToUrl` (`navigateToDirectory`). Note: because Compose skips `ReadmePreviewCard` when its inputs are unchanged and remembers the `AndroidView.update` lambda (`BrowserScreen.kt:1150-1156, 1236-1249`), unrelated recompositions such as `dirSizes` updates do *not* reload the WebView.
  - **Consequence**: Typing in the search bar rebuilds and reloads the README WebView whenever a keystroke changes the number of matching entries (shifting the unkeyed item's position); after 401 auth updates or reusing the WebView across directories of equal entry count, `WebViewClient` uses stale credentials/base URL; and clicking a same-host file link inside a README replaces the folder view with `SingleFileModeCard` instead of opening the file viewer. Tapping an in-page `#anchor` link does nothing on a device: no scroll and no request, because the rendered headings carry no `id` attributes.

- **`VIEW-03` [Medium | Verified] Large-file code viewer (>150,000 chars) breaks in-file search, and wrapped gutters create unbounded `Text` composables**
  - **Evidence**: When `text.length > 150_000`, `ViewerScreen.kt:412-440` sets `highlightedText = AnnotatedString("")` and `ViewerScreen.kt:497-542` renders plain `lineText: String` inside `LazyColumn` without applying `searchQuery`, even though the search icon and input bar remain active (`ViewerScreen.kt:181, 448-474`). Meanwhile, when `wordWrap == true` in `ViewerScreen.kt:559-587` (<=150k chars) and when `settings.showLineNumbers` is enabled (the default) in `EditorScreen.kt:353-381`, the line-number gutter instantiates one `Text` composable per logical line inside a non-lazy `Box`.
  - **Consequence**: Searching in files larger than 150 KB silently produces no highlights; viewing or editing files with thousands of short lines creates thousands of simultaneous `Text` nodes in composition, degrading frame times and memory usage.

- **`VIEW-04` [Medium | Verified] Uncapped PDF preview downloads, leaked partial files on failure, and distorted PDF aspect ratios**
  - **Evidence**: `DocumentSessionCoordinator.kt:151-183` downloads PDFs into `cacheDir/pdf_preview/` with no byte cap (unlike `fetchRawText`'s 4 MiB cap, itself subject to `VIEW-11`), discards `onProgress`, and does not delete `cacheFile` in `catch` blocks (bounded over time to roughly 3 retained files by `cleanupOldPdfCacheFiles` at `:190-195`). `ViewerScreen.kt:711-712` clamps rendered bitmap width (`coerceIn(600, 2200)`) and height (`coerceIn(600, 3200)`) independently. When `renderPage` returns `null` (`ViewerScreen.kt:758-761`), `isFailed` is not set.
  - **Consequence**: Opening a very large PDF can exhaust internal app cache with no progress readout; cancelled/failed previews leave corrupt files in `cacheDir/pdf_preview/` until rotated out; wide landscape or tall narrow PDF pages render stretched/squashed; and page render failures show a blank or stale page silently.

- **`VIEW-09` [Medium | Verified] Large Markdown files are composed all at once in a non-lazy `Column`**
  - **Evidence**: `MarkdownRenderer.kt:253-255` renders all parsed `MarkdownBlock`s inside a single non-lazy `Column` (`blocks.forEach { ... }`) for files up to the 4 MiB text limit, in both `ViewerScreen` and `EditorScreen`'s Markdown preview. The 150,000-character `LazyColumn` fallback used by `CodeViewerBody` does not apply to Markdown.
  - **Consequence**: Opening or previewing large Markdown files instantiates all blocks (and runs inline formatting during composition) up front rather than lazily, risking jank or high memory use on large documents. (Actual frame-time impact was not measured on a device.)

- **`VIEW-05` [Low | Verified] `MainActivity` eagerly instantiates and discards a redundant `AppContainer` and `coil.ImageLoader` on every configuration change**
  - **Evidence**: `MainActivity.kt:74, 80` declares `private val appContainer: AppContainer by lazy { AppContainer(applicationContext) }` on the `ComponentActivity` and evaluates it eagerly as an argument to `MainViewModel.Factory(appContainer)`. `AppContainer.kt:22-24` constructs a new `coil.ImageLoader` on each instantiation. In Coil `2.7.0`, both `memoryCacheLazy` and `diskCacheLazy` (`SingletonDiskCache`) are initialized lazily (`ImageLoader.kt:532-533`) and `SystemCallbacks` holds the loader via `WeakReference` (`SystemCallbacks.kt:25, 89`), so the discarded loader neither opens caches nor leaks.
  - **Consequence**: On every Activity recreation (screen rotation, split-screen resize, theme change), a new `AppContainer`, `SettingsRepository`, `ServerRepository`, `MiniserveClient`, and `ImageLoader` wrapper are unnecessarily allocated and immediately discarded because `MainViewModel` survives in the `ViewModelStore` holding the original `AppContainer`.

- **`VIEW-06` [Low | Verified] Overlapping directory load `finally` clobbers loading state; root-tab fast-path is unreachable**
  - **Evidence**: `BrowserCoordinator.kt:387-391` sets `isLoading = false, isRefreshing = false` unconditionally in `finally` without checking whether `directoryLoadJob` has been replaced by a newer load. `BrowserCoordinator.kt:144-152` checks `currentListing.currentUrl.trimEnd('/') == endpoint.baseUrl.trimEnd('/')`, which is always `false` because `fetchListing` appends `?sort=...&order=...` to `currentUrl`. (The compiler warning `Condition is always 'true'` at line 152 is unrelated: it concerns the redundant `currentListing != null` check.)
  - **Consequence**: Rapid folder taps can prematurely clear the loading spinner before the newer load finishes; tapping the Browse tab at root always triggers a redundant network fetch instead of scrolling to top. (Scroll offsets saved by `snapshotFlow` at `BrowserScreen.kt:178-190` remain keyed to `listing?.currentUrl`, the listing still on screen.)

- **`VIEW-07` [Low | Verified] Server profile management and 401 UI state inconsistencies**
  - **Evidence**: (1) `ConnectScreen.kt:151-155` initializes `showAdvancedAuth` once with unkeyed `rememberSaveable`, so editing an authenticated/TLS profile (`ConnectionCoordinator.kt:67-76`) or hitting `401` (`:163-171`) leaves auth fields collapsed. (2) `ConnectionCoordinator.kt:164` calls `onPartialEndpointActivated(endpoint)` on `401`, overwriting `_activeEndpoint` while `browserState.listing` still shows a previously connected server. (3) Deleting a profile currently loaded for edit leaves `editingProfileId != 0L` (`ConnectionCoordinator.kt:82-86`), causing `ServerRepository.kt:14-20` to run `dao.update` on a deleted row (0 rows affected; profile silently unsaved). (4) `ConnectScreen.kt:607-615` deletes saved profiles on a single tap with no confirmation or undo, adjacent to the Edit button. (5) `ServerProfile.lastPath` is updated on every navigation and shown on saved cards (`ConnectScreen.kt:591`), but `ConnectionCoordinator.kt:129-134` and `MainViewModel.kt:177-180` always connect to `endpoint.baseUrl` root.
  - **Consequence**: Confusing profile-edit and auth-error UX, silent loss of a re-saved profile after edit+delete, accidental single-tap profile deletion, and misleading `"Last path"` display that is never resumed.

- **`VIEW-08` [Low | Verified] Custom Markdown parser defects and lack of inline media playback**
  - **Evidence**: In `MarkdownRenderer.kt`, `headingRegex` (`:65`) requires whitespace after `#`, while the paragraph loop (`:198`) breaks on any `cur.startsWith("#")`, causing lines such as `#hashtag` to fall into `else { i++ }` (`:215`) and be silently omitted; `formatInlineMarkdown` (`:554-578`) styles `[label](url)` links without any click handler and discards URLs; `![alt](url)` images are unhandled; `MathBlock` (`:375-394`) renders raw LaTeX text in serif italic rather than typeset math; `Blockquote` accent bar (`:296-303`) hardcodes `.height(24.dp)` (`:302`) instead of full height. In `ViewerScreen.kt:373-381, 830-889`, `ViewerKind.MEDIA` (audio/video) has no inline player and launches `Intent.ACTION_VIEW` with the raw URL (without Basic Auth headers or `allowInsecureTls`).
  - **Consequence**: Markdown documents silently lose `#hashtag` lines, show broken image syntax and unclickable links, and display unrendered LaTeX; audio/video files on password-protected or self-signed servers cannot stream externally via `"Open URL"`.

- **`VIEW-10` [Low | Verified] Saving a server profile can silently overwrite or delete another profile sharing the same URL**
  - **Evidence**: `ServerRepository.saveOrUpdate` (`ServerRepository.kt:9-32`) treats normalized `baseUrl` as unique: when creating a new profile (`id == 0L`) whose URL already exists (`:22-28`), it overwrites the existing row; when editing an existing profile (`id != 0L`) to a URL already owned by another row (`:14-18`), it calls `dao.deleteById(existingByUrl.id)` before updating.
  - **Consequence**: Adding a second account (different credentials) for the same server silently overwrites the first profile, and editing one profile's URL to match another silently deletes the other profile without warning.

- **`VIEW-11` [Low | Verified] The 4 MiB text limit is enforced only after full allocation when `Content-Length` is omitted**
  - **Evidence**: `MiniserveClient.fetchRawText` (`MiniserveClient.kt:185-196`) checks `body.contentLength() > maxBytes` first, then reads the entire response into memory via `body.bytes()` before checking `bytes.size > maxBytes`.
  - **Consequence**: If the server omits `Content-Length` (e.g., chunked transfer encoding), an oversized text or binary response is buffered completely in memory before being rejected, risking `OutOfMemoryError`.

---

### 6.5 Security & Privacy

**What is sound**
- `ReadmePreviewCard` explicitly disables WebView JavaScript (`settings.javaScriptEnabled = false`, `BrowserScreen.kt:1177`).
- `OkHttpClientFactory.kt:122-131` scopes Basic Auth `Authorization` headers to requests matching the configured host. (HTTPS→HTTP downgrade is *not* reliably refused—see `SEC-03` and `SEC-06`.)
- `FileProvider` is non-exported (`AndroidManifest.xml:34`).
- No hardcoded secrets, API keys, or private keys exist in tracked files (scanned all 74 tracked files); no `android.util.Log` or `println` calls log credentials or URLs.

**Problems**

- **`SEC-01` [Critical | Verified] Plaintext Basic Auth passwords stored in SQLite and included in Android Auto Backup and device transfer**
  - **Evidence**: `ServerProfile.kt:13` stores `password: String` unencrypted in Room SQLite (`miniclient.db`, `AppDatabase.kt:21`; verified generated DDL `password TEXT NOT NULL`). `AndroidManifest.xml:9-11` sets `android:allowBackup="true"`, `android:fullBackupContent="@xml/backup_rules"`, and `android:dataExtractionRules="@xml/data_extraction_rules"`. Both `app/src/main/res/xml/backup_rules.xml:1-13` and `app/src/main/res/xml/data_extraction_rules.xml:1-19` contain only commented-out templates (`<!-- TODO: Use <include> and <exclude> ... -->`), under which Android applies its default full backup policy including `databases/`.
  - **Consequence**: Users' `miniserve --auth` passwords are stored in plaintext on disk and, by default, automatically uploaded to Google Cloud Backup and transferred during device-to-device migration (as well as exposed via `adb backup` on API < 31 or rooted access).

- **`SEC-02` [High | Verified] `allowInsecureTls` completely disables all TLS certificate and hostname verification**
  - **Evidence**: `OkHttpClientFactory.kt:137-157` (`configureTrustAll`, annotated `@SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")`) installs an `X509TrustManager` with empty `checkClientTrusted`/`checkServerTrusted` methods and sets `hostnameVerifier { _, _ -> true }`. `ConnectScreen.kt:349-356` labels this `"Allow self-signed HTTPS"` and persists it per profile (`ServerProfile.kt:14`).
  - **Consequence**: For any profile with this toggle enabled, active man-in-the-middle attackers on shared Wi-Fi or upstream networks can present any arbitrary certificate for any hostname, intercepting Basic Auth credentials and all transferred files silently with no certificate fingerprint/TOFU check.

- **`SEC-03` [Medium | Verified] Global cleartext HTTP allowed, Basic Auth scheme/port matching flaws on manual redirects, and incomplete in-memory credential eviction**
  - **Evidence**: (1) `AndroidManifest.xml:17` sets `android:usesCleartextTraffic="true"` globally with no `networkSecurityConfig` restricting cleartext to local/RFC1918 networks. (2) `OkHttpClientFactory.kt:123-125` allows `Authorization` whenever `reqUrl.port == key.port` (without comparing `scheme`, so an `https://host:8443` base attaches credentials to `http://host:8443`, while default `443 -> 80` is blocked only by port mismatch) and whenever `(key.scheme == "http" && reqUrl.scheme == "https" && (reqUrl.port == 443 || key.port == 80))` (so `key.port == 80` matches *any* HTTPS port on the same host). Note: OkHttp `4.12.0`'s automatic redirect follower strips `Authorization` whenever scheme, host, or port changes (`RetryAndFollowUpInterceptor.kt:326-328`) and does not re-run the application interceptor, so automatic redirects do *not* carry credentials across scheme/port changes (causing the opposite failure in `PROT-10`); this flaw applies to direct calls made via `OkHttpClientFactory.create(endpoint)` and to the app's own manual POST redirect loop (`MiniserveClient.kt:402-435`), which issues a fresh `Call` per hop. (3) `BrowserCoordinator.kt:272-292` (`submitBasicAuthRetry`) updates credentials without calling `container.onProfilesMutated()`, leaving the old `ClientCacheKey` (containing plaintext password) in `OkHttpClientFactory.clientCache`; `MainViewModel.kt:282-289` (`deleteSavedProfile`) does not clear `_activeEndpoint` or `activeEndpointForImages` if the active profile is deleted.
  - **Consequence**: Plaintext HTTP (and Base64 Basic Auth) is allowed to any internet host; manual POST redirects can leak Basic Auth credentials across same-port HTTPS→HTTP downgrades or from port 80 to arbitrary HTTPS ports; and old or deleted credentials linger in memory.

- **`SEC-04` [Medium | Verified] Private server files persist in unencrypted disk caches and WebView allows external subresources and arbitrary URI schemes**
  - **Evidence**: (1) `OkHttpClientFactory.kt:110-112` (`clearImageCaches`) clears only `imageLoader.memoryCache`, not `imageLoader.diskCache`; `DocumentSessionCoordinator.kt:155, 190-195` retains up to ~3 unencrypted PDFs in `cacheDir/pdf_preview/` and never clears them on endpoint switch or profile deletion. (2) `ReadmePreviewCard`'s `WebView` (`BrowserScreen.kt:1174-1232`) leaves `shouldInterceptRequest` (`:1180-1207`) returning `null` for non-same-origin URLs (allowing Chromium to fetch third-party external subresources directly), and `shouldOverrideUrlLoading` (`:1220-1228`) passes any non-same-host URI scheme to `Intent(Intent.ACTION_VIEW, targetUri)` without validating `http`/`https`. (Note: because the app declares `targetSdk = 36`, Android `WebSettings` defaults `allowFileAccess` to `false` for apps targeting API 30+.)
  - **Consequence**: Images and PDFs viewed on authenticated servers remain unencrypted in app cache after switching or deleting the server profile; untrusted README HTML can trigger external network requests/tracking beacons or launch arbitrary Android URI schemes via taps.

- **`SEC-06` [Low | Verified] A same-host redirect can permanently downgrade a saved server profile from HTTPS to HTTP**
  - **Evidence**: `MiniserveClient.resolveCanonicalBaseUrl` (`MiniserveClient.kt:472-484`) replaces the initial URL's `scheme` and `port` with `finalListingUrl`'s `scheme` and `port` whenever the hosts match, without preventing `https` → `http` downgrades. `ConnectionCoordinator.kt:136-152` persists this rewritten `baseUrl` into Room (`ServerProfile`).
  - **Consequence**: If an `https://` endpoint redirects to `http://` on the same host and the HTTP endpoint serves a listing without requiring authentication on that redirected request, MiniClient permanently saves `http://` as the profile URL and sends stored Basic Auth credentials in cleartext on subsequent requests.

- **`SEC-05` [Low | Verified] 401 Auth dialog password field omits `KeyboardType.Password`**
  - **Evidence**: `BrowserScreen.kt:817-824` applies `PasswordVisualTransformation()` to `authPass` but omits `keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)` (unlike `ConnectScreen.kt:308-312`).
  - **Consequence**: Soft keyboards may enable autocorrect, suggestions, or learned-word caching on passwords entered in the in-browser 401 prompt.

---

### 6.6 Build, Tooling, Testing & Codebase Hygiene

**What is sound**
- Debug, release, unit-test, and AndroidTest Kotlin sources compile cleanly with 0 errors; `lintVitalRelease` and `lintDebug` report 0 errors.
- Modern AndroidX stack (Compose BOM, Room KSP, DataStore, Navigation type-safe routes) with clear package layout (`data`, `ui`, `util`), aside from two screens (`BrowserScreen.kt:1194`, `TransfersScreen.kt:213, 218`) calling lower-layer helpers directly.

**Problems**

- **`BUILD-01` [Medium | Verified] Clean checkout cannot assemble debug or AndroidTest APKs and lacks Gradle Wrapper**
  - **Evidence**: `app/build.gradle.kts:36-41, 56` assigns `debug` to `debugConfig` (`${rootDir}/debug.keystore`), which `.gitignore:18` excludes; `gradle assembleDebug` and `gradle assembleDebugAndroidTest` fail at `:app:validateSigningDebug` / `:app:validateSigningDebugAndroidTest`. Only `gradle/wrapper/gradle-wrapper.properties` is committed; `gradlew`, `gradlew.bat`, and `gradle-wrapper.jar` are absent.
  - **Consequence**: Developers and CI environments outside Google AI Studio cannot build installable debug APKs or run `./gradlew` without manually installing Gradle 9.3.1 and generating `debug.keystore`.

- **`BUILD-02` [Medium | Verified] Minimal automated test coverage**
  - **Evidence**: Only 5 non-boilerplate tests exist (`MiniserveProtocolTest.kt`, testing synthetic HTML parsing, `FileTypeUtils`, `sha256AndSize`, `parseMarkdownBlocks`, and `UserSettings` defaults). Zero tests cover `MiniserveClient` HTTP/redirect/error mapping, `OkHttpClientFactory`, `ServerRepository`, `SettingsRepository`, `DownloadSaver`, `BrowserCoordinator`, `ConnectionCoordinator`, `DocumentSessionCoordinator`, `TransferQueueCoordinator`, `MainViewModel`, or any Compose UI screen—despite declaring `compose-ui-test-junit4`, `kotlinx-coroutines-test`, `espresso-core`, and embedding `testTag`s across screens.
  - **Consequence**: High-impact defects (`PROT-01`, `PROT-02`, `PROT-03`, `EDIT-05`, `EDIT-06`, `XFER-01`, `VIEW-01`) shipped undetected and pose a material obstacle to changing the codebase safely.

- **`BUILD-03` [Low | Verified] Unminified release builds and densityless high-resolution JPEGs**
  - **Evidence**: `app/build.gradle.kts:46-48` sets `isMinifyEnabled = false` and `isCrunchPngs = false` for `release`, while active dependencies include `material-icons-extended` and unused `okhttp3:logging-interceptor`. Android Lint (`IconLocation`) flags `app/src/main/res/drawable/img_endpoint_hero.jpg` (1376×768, 489 KB) and `ic_miniserve_fg.jpg` (1024×1024, 352 KB) placed in densityless `res/drawable/` instead of `drawable-nodpi/`.
  - **Consequence**: Release APKs include all unshrunk/unobfuscated code and unused Material icons, inflating download size. On Android 7.0–8.1 (API 24–27), densityless bitmap drawables are treated as `mdpi` (160 dpi) and upscaled 3x–4x in RAM on high-DPI devices (e.g., ~38 MB ARGB_8888 bitmap for `img_endpoint_hero.jpg` on an `xxhdpi` screen); on Android 9+ (API 28+), apps targeting API 28+ (`targetSdk = 36`) use `ImageDecoder`, which skips upscaling (`ImageDecoder.java:2070-2075`), so the hero image decodes at ~4.2 MB (1376 × 768 × 4 bytes).

- **`BUILD-04` [Low | Verified] Committed AI Studio artifacts, unused plugins/dependencies, dead code, and compiler/lint warnings**
  - **Evidence**: `public/assets/aistudio/` commits 3 files totaling 597 KB / 16,593 lines (62% of text lines in the repo, including a 556 KB Repomix dump of `miniserve`). Active unused plugins (`google-services`, `secrets`), `.env.example`, and `metadata.json:5` (`"MAJOR_CAPABILITY_SERVER_SIDE_GEMINI_API"`) reflect an AI Studio template unused by the app; `namespace = "com.example"` (`app/build.gradle.kts:13`), `Theme.MyApplication` (`themes.xml:4`), and all 7 entries in `colors.xml` are unused template remnants. Unused code exists in `MiniserveHtmlParser.isMiniserveViewerHtml` (`:27`), `OkHttpClientFactory.createImageLoader` (`:101`), `MiniserveClient.sha256Hex(InputStream)` (`:491`), `DocumentSessionCoordinator.updateEditorContent` (`:285`), `EditorUiState.content`/`hasUnsavedChanges`/`saveSucceeded`/`lastSavedFileUrl`/`lastSavedFileName` (`:53-65`), `RawTextResult.eTag` (`:43`, reflecting unimplemented optimistic concurrency in `EDIT-10`), `DirectoryListing.singleFileContentType` (`:82`), and `MainViewModel.connectToEndpoint` (`:297`). Compilation emits 4 warnings; `lintDebug` emits 58 warnings (20 non-dependency warnings; dependency-version warning count varies when offline).
  - **Consequence**: Repository bloat, misleading project metadata/build warnings, and dead symbols that obscure live code paths.

- **`BUILD-05` [Low | Verified] Localization, typography, icon, and touch-target gaps**
  - **Evidence**: Searched `app/src/` for `stringResource`: 0 matches (`strings.xml` holds only `app_name`; all UI copy is hardcoded English). All three bundled fonts (`inter.ttf`, `jetbrains_mono.ttf`, `space_grotesk.ttf`) are static single-weight TTFs (no `fvar` table) mapped identically to 4 weights in `Type.kt:11-29`. `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml:5` maps `<monochrome>` to `ic_launcher_foreground.xml` -> opaque JPEG `ic_miniserve_fg.jpg` (no alpha channel), and Lint flags all 5 `mipmap-*/ic_launcher.png` files with `IconLauncherShape`. `MarkdownRenderer.kt:351` sizes the code-copy `IconButton` to `32.dp` and `BrowserScreen.kt:874` pads breadcrumb chips vertically by `6.dp` (~28 dp height), below the 48 dp accessibility touch target. Three icons use deprecated non-AutoMirrored variants (`BrowserScreen.kt:664`, `TransfersScreen.kt:388`, `ViewerScreen.kt:881`) despite `supportsRtl="true"`.
  - **Consequence**: App cannot be localized via Android resources; bold/semibold typography weights do not actually thicken; themed monochrome launcher icons render as a solid opaque square; small interactive targets reduce touch accessibility; and 3 icons do not mirror in RTL locales.

---

## 7. Coverage

### 7.1 Tracked File Coverage (74 / 74 Accounted For)

| File Path | Type | Read Status |
| :--- | :--- | :--- |
| `.env.example` | Config | Read in full (7 L) |
| `.gitignore` | Config | Read in full (18 L) |
| `app/.gitignore` | Config | Read in full (1 L) |
| `app/build.gradle.kts` | Build | Read in full (147 L) |
| `app/proguard-rules.pro` | Build | Read in full (21 L) |
| `build.gradle.kts` | Build | Read in full (8 L) |
| `gradle.properties` | Build | Read in full (28 L) |
| `gradle/libs.versions.toml` | Build | Read in full (109 L) |
| `gradle/wrapper/gradle-wrapper.properties` | Build | Read in full (7 L) |
| `metadata.json` | Config | Read in full (6 L) |
| `settings.gradle.kts` | Build | Read in full (27 L) |
| `app/src/main/AndroidManifest.xml` | Manifest | Read in full (42 L) |
| `app/src/main/java/com/example/MainActivity.kt` | Source | Read in full (472 L) |
| `app/src/main/java/com/example/data/AppContainer.kt` | Source | Read in full (41 L) |
| `app/src/main/java/com/example/data/local/AppDatabase.kt` | Source | Read in full (26 L) |
| `app/src/main/java/com/example/data/local/ServerProfile.kt` | Source | Read in full (26 L) |
| `app/src/main/java/com/example/data/local/ServerProfileDao.kt` | Source | Read in full (32 L) |
| `app/src/main/java/com/example/data/local/ServerRepository.kt` | Source | Read in full (45 L) |
| `app/src/main/java/com/example/data/local/SettingsRepository.kt` | Source | Read in full (105 L) |
| `app/src/main/java/com/example/data/model/MiniserveModels.kt` | Source | Read in full (125 L) |
| `app/src/main/java/com/example/data/network/MiniserveClient.kt` | Source | Read in full (511 L) |
| `app/src/main/java/com/example/data/network/MiniserveHtmlParser.kt` | Source | Read in full (254 L) |
| `app/src/main/java/com/example/data/network/OkHttpClientFactory.kt` | Source | Read in full (158 L) |
| `app/src/main/java/com/example/ui/components/MarkdownRenderer.kt` | Source | Read in full (599 L) |
| `app/src/main/java/com/example/ui/navigation/NavRoutes.kt` | Source | Read in full (37 L) |
| `app/src/main/java/com/example/ui/screens/BrowserScreen.kt` | Source | Read in full (1,292 L) |
| `app/src/main/java/com/example/ui/screens/ConnectScreen.kt` | Source | Read in full (620 L) |
| `app/src/main/java/com/example/ui/screens/EditorScreen.kt` | Source | Read in full (558 L) |
| `app/src/main/java/com/example/ui/screens/SettingsScreen.kt` | Source | Read in full (335 L) |
| `app/src/main/java/com/example/ui/screens/TransfersScreen.kt` | Source | Read in full (401 L) |
| `app/src/main/java/com/example/ui/screens/ViewerScreen.kt` | Source | Read in full (889 L) |
| `app/src/main/java/com/example/ui/theme/Color.kt` | Source | Read in full (36 L) |
| `app/src/main/java/com/example/ui/theme/Theme.kt` | Source | Read in full (122 L) |
| `app/src/main/java/com/example/ui/theme/Type.kt` | Source | Read in full (106 L) |
| `app/src/main/java/com/example/ui/viewmodel/BrowserCoordinator.kt` | Source | Read in full (456 L) |
| `app/src/main/java/com/example/ui/viewmodel/ConnectionCoordinator.kt` | Source | Read in full (187 L) |
| `app/src/main/java/com/example/ui/viewmodel/DocumentSessionCoordinator.kt` | Source | Read in full (500 L) |
| `app/src/main/java/com/example/ui/viewmodel/MainViewModel.kt` | Source | Read in full (456 L) |
| `app/src/main/java/com/example/ui/viewmodel/TransferQueueCoordinator.kt` | Source | Read in full (436 L) |
| `app/src/main/java/com/example/util/DownloadSaver.kt` | Source | Read in full (148 L) |
| `app/src/main/java/com/example/util/FileTypeUtils.kt` | Source | Read in full (130 L) |
| `app/src/main/java/com/example/util/SyntaxHighlighter.kt` | Source | Read in full (143 L) |
| `app/src/main/res/drawable/ic_launcher_background.xml` | Resource | Read in full (5 L) |
| `app/src/main/res/drawable/ic_launcher_foreground.xml` | Resource | Read in full (8 L) |
| `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml` | Resource | Read in full (6 L) |
| `app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml` | Resource | Read in full (6 L) |
| `app/src/main/res/values/colors.xml` | Resource | Read in full (10 L) |
| `app/src/main/res/values/strings.xml` | Resource | Read in full (3 L) |
| `app/src/main/res/values/themes.xml` | Resource | Read in full (5 L) |
| `app/src/main/res/xml/backup_rules.xml` | Resource | Read in full (13 L) |
| `app/src/main/res/xml/data_extraction_rules.xml` | Resource | Read in full (19 L) |
| `app/src/main/res/xml/file_paths.xml` | Resource | Read in full (5 L) |
| `app/src/test/java/com/example/ExampleRobolectricTest.kt` | Test | Read in full (21 L) |
| `app/src/test/java/com/example/ExampleUnitTest.kt` | Test | Read in full (16 L) |
| `app/src/test/java/com/example/MiniserveProtocolTest.kt` | Test | Read in full (213 L) |
| `app/src/androidTest/java/com/example/ExampleInstrumentedTest.kt` | Test | Read in full (22 L) |
| `public/assets/aistudio/aistudio-20261116-01_dfaaaab3.md` | Artifact | Read in full (132 L; treated as unverified text) |
| `public/assets/aistudio/aistudio-20261116-02_7d2c2e22.md` | Artifact | Read in full (96 L; treated as unverified text) |
| `public/assets/aistudio/repomix-output_e9ae75ac.xml` | Generated | Inspected header, `<file>` index, `Cargo.toml` section, and scanned for secrets (16,365 L; generated Repomix export of `miniserve` `0.35.0-azraftaohid.5`). |
| `app/src/main/res/drawable/ic_miniserve_fg.jpg` | Binary | Inspected metadata (`file`, size): 351,980 B, 1024×1024 JPEG; adaptive icon foreground/monochrome. |
| `app/src/main/res/drawable/img_endpoint_hero.jpg` | Binary | Inspected metadata (`file`, size): 489,416 B, 1376×768 JPEG; Connect screen hero banner. |
| `app/src/main/res/font/{inter,jetbrains_mono,space_grotesk}.ttf` (3 files) | Binary | Inspected TTF header tables: all 3 are static single-weight fonts (`fvar` absent). |
| `app/src/main/res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher{,_round}.png` (10 files) | Binary | Inspected dimensions/format (`file`, Lint): 48px–192px RGBA PNG launcher icons. |

### 7.2 Step 5 Blind-Spot Check: ISO/IEC 25010:2023

| Characteristic | Result | Findings / Rationale |
| :--- | :--- | :--- |
| **Functional suitability** | Findings reported | `PROT-01`, `PROT-02`, `PROT-03`, `PROT-04`, `PROT-06`, `PROT-07`, `PROT-08`, `PROT-10`, `EDIT-01`, `EDIT-02`, `EDIT-06`, `EDIT-07`, `EDIT-08`, `EDIT-09`, `EDIT-10`, `XFER-01`, `VIEW-03`, `VIEW-08` (no inline media player, display-only Pastebin badge), `VIEW-10`. |
| **Performance efficiency** | Findings reported | `PROT-07` (up to 40 wasted `DirSize` POSTs), `VIEW-01` (duplicate HTTP fetch on in-flight text/Markdown/PDF opens), `VIEW-02` (WebView rebuild when search changes match count), `VIEW-03` (unbounded per-line `Text` composables in gutters), `VIEW-04` (uncapped PDF downloads), `VIEW-05` (redundant per-rotation `AppContainer`/`ImageLoader` instantiation), `VIEW-09` (non-lazy Markdown composition), `VIEW-11` (chunked text fully allocated before 4 MiB check), `XFER-04` (uncancelled OkHttp calls on coroutine cancellation), `BUILD-03` (densityless JPEGs upscaled on API 24–27, unminified release APK). |
| **Compatibility** | Findings reported | `PROT-01`, `PROT-05`, `PROT-09`, `PROT-10`, `EDIT-06` (non-UTF-8 files), `XFER-01` (API 24–28 download failure), Section 5 fork vs upstream `miniserve` differences (`DirSize` prefix bug on upstream `v0.35.0`, `--viewers` query params, plain README escaping). |
| **Interaction capability** | Findings reported | `PROT-01`, `PROT-05`, `PROT-06`, `EDIT-04`, `VIEW-07`, `VIEW-10`, `BUILD-05` (no localization, small touch targets, static font weights, RTL icon deprecations). |
| **Reliability** | Findings reported | `EDIT-01` (non-atomic delete-before-upload), `EDIT-03` (lost unsaved edits on process death), `EDIT-05` (lost unsaved edits on rotation/config change), `EDIT-07` (save enabled on failed load), `EDIT-08` (slow save rebinding to wrong file), `EDIT-09` (Replace after Save As conflict acting on original file), `EDIT-10` (no ETag concurrency check), `XFER-02` (no background transfer survival, 60 s upload read timeout), `XFER-03` (launch/map race), `XFER-04` (coroutine cancellation does not stop HTTP calls), `VIEW-06` (`finally` clobber). |
| **Security** | Findings reported | `SEC-01`, `SEC-02`, `SEC-03`, `SEC-04`, `SEC-05`, `SEC-06`, `PROT-03`. |
| **Maintainability** | Findings reported | `BUILD-01`, `BUILD-02`, `BUILD-04`; `AppDatabase` sets `exportSchema = false` with no migration scaffolding (acceptable at schema v1, noted as an obstacle once v2 schema changes occur). |
| **Flexibility** | Findings reported | `XFER-01` (fails on API 24–28 despite `minSdk = 24`); `BUILD-01` (tied to AI Studio `debug.keystore` and missing Gradle Wrapper); adaptive `NavigationBar`/`NavigationRail` works across compact and wide screens (`MainActivity.kt:207-247`). |
| **Safety** | N/A | MiniClient is a general-purpose HTTP file browser/editor with no physical, life-safety, or cyber-physical hazard surface. |

### 7.3 Step 5 Blind-Spot Check: OWASP MASVS (v2.0 / v2.1)

| Control Group | Result | Findings / Rationale |
| :--- | :--- | :--- |
| **MASVS-STORAGE** | Findings reported | `SEC-01` (plaintext passwords in Room `miniclient.db` backed up via Auto Backup / D2D transfer), `SEC-04` (unencrypted Coil disk cache and `pdf_preview` cache retained across endpoint switches/deletions), `SEC-05` (401 dialog password input missing `KeyboardType.Password`). Confirmed zero sensitive `Log.*` statements across `app/src/main/java/`. |
| **MASVS-CRYPTO** | Examined; related to `SEC-01` | App uses `SHA-256` (`MiniserveClient.kt:487, 496`) for upload integrity (`X-File-Hash`) and `SecureRandom` in `SSLContext.init` (`OkHttpClientFactory.kt:153`). No broken custom ciphers are used, but sensitive credentials are not encrypted at rest (`SEC-01`). |
| **MASVS-AUTH** | Findings reported | Only HTTP Basic Auth is implemented (matching `miniserve`). Covered by `SEC-01`, `SEC-03` (scheme/port matching flaws on manual redirects & stale cached credentials on 401 retry / active-profile delete), `SEC-06` (persistent HTTPS→HTTP profile downgrade), `PROT-09` (ISO-8859-1 encoding breaking all non-ASCII credentials), `PROT-10` (401 on HTTP→HTTPS redirects), and `VIEW-07` (`401` partial endpoint overwrite). No biometric/session lock exists. |
| **MASVS-NETWORK** | Findings reported | `SEC-02` (`allowInsecureTls` trust-all `X509TrustManager` + wildcard `hostnameVerifier`), `SEC-03` (global `usesCleartextTraffic="true"` with no `networkSecurityConfig`, same-port HTTPS→HTTP credential attachment on manual redirects), `SEC-06` (persistent HTTPS→HTTP profile downgrade), `PROT-03` (`301`/`302` POST-to-GET redirect mishandling and `307`/`308` to `2xx`). |
| **MASVS-PLATFORM** | Findings reported | `SEC-04` (arbitrary non-same-origin URI schemes forwarded to `ACTION_VIEW`, external WebView subresources bypassing OkHttp); `XFER-01` (`FileProvider` misconfiguration). Confirmed `FileProvider` is `exported="false"`, `javaScriptEnabled = false` on WebView, `allowFileAccess` defaults to `false` under `targetSdk = 36`, and merged manifest adds no unexpected exported components or permissions. |
| **MASVS-CODE** | Findings reported | `BUILD-01` (signing/build hygiene), `BUILD-02` (test coverage), `BUILD-03` (`isMinifyEnabled = false` on release), `BUILD-04` (unused plugins/deps/artifacts). Verified `coil-compose:2.7.0` transitively resolves `okhttp:4.12.0` and `okio:3.9.0`. |
| **MASVS-RESILIENCE** | N/A (with note) | No anti-tampering, root detection, or anti-instrumentation controls exist; these are generally inapplicable for an open personal LAN file client. Release builds do ship unminified (`BUILD-03`). |
| **MASVS-PRIVACY** | Examined, nothing to report | App collects no analytics, telemetry, crash reporting, advertising IDs, location, or third-party SDK tracking (Firebase/Google Services/Location dependencies are commented out; merged manifest requests only `INTERNET` and `ACCESS_NETWORK_STATE`). |

---

## 8. Unknowns and Questions for the Owner

1. **Which `miniserve` codebase and version is deployed beyond the development server (which runs the fork): upstream `svenstaro/miniserve` (e.g., `v0.35.0`) or the `azraftaohid/miniserve` fork (`0.35.0-azraftaohid.5`)?**
   - *What depends on the answer*: Both `~/project/miniserve` and `public/assets/aistudio/repomix-output_e9ae75ac.xml` are the `azraftaohid` fork (`0.35.0-azraftaohid.5`), which adds `--viewers` (`?raw=true`, `?download=true` on files), server-side MathML/Syntect rendering, path filters, and `route_prefix` stripping in `DirSize`. Whether MiniClient must maintain compatibility with upstream `svenstaro/miniserve`, the fork, or both determines which Section 5 divergences (such as `DirSize` under `--route-prefix`, viewer query parameters, and plain-text README HTML escaping) apply.

2. **Which `miniserve` launch flags are used in your server configuration(s) beyond the development server?** (Specifically: `-u`/`--upload-files`, `-U`/`--mkdir`, `-R`/`--rm-files`, `-o`/`--on-duplicate-files`, `--auth`/`--auth-file`, `--tls-cert`/`--tls-key`, `--route-prefix`/`--random-route`, `--directory-size`, `--readme`, `--viewers`, `-r`/`-g`/`-z`, `--file-external-url`, `--index`/`--spa`, single-file mode, `--pastebin`.)
   - *What depends on the answer*: Whether in-place file editing hits `409 Conflict` (`EDIT-01`), silently overwrites (`EDIT-07`, `EDIT-10`), or triggers rename-induced viewer desynchronization (`EDIT-02`); whether mutation errors return raw HTML pages (`PROT-05`); whether `DirSize` POSTs are useful or purely wasted traffic (`PROT-07`); and whether single-file mode (`PROT-04`) is used.

3. **What network topology and threat model apply (home LAN/VPN only vs. public internet/shared Wi-Fi; direct `miniserve` vs. behind a reverse proxy or SSO gateway)?**
   - *What depends on the answer*: Determines the practical risk of global cleartext HTTP (`SEC-03`), persistent HTTPS→HTTP profile downgrade (`SEC-06`), trust-all `allowInsecureTls` (`SEC-02`), cloud-backed-up plaintext passwords (`SEC-01`), HTTP→HTTPS auth failures (`PROT-10`), and whether `301`/`302`/`307` redirect mishandling during POST mutations (`PROT-03`) can occur in deployment.

4. **What minimum Android version must MiniClient actually support (`minSdk = 24` / Android 7–9, or only Android 10+ / API 29+)?**
   - *What depends on the answer*: On Android 7.0–9.0 (API 24–28), `XFER-01` breaks 100% of downloads (and on API 24–27, `BUILD-03` triggers 3x–4x drawable bitmap upscaling). If API 24–28 devices are actively targeted, `XFER-01` represents a total loss of download functionality for those users.

5. **Is MiniClient intended to be built and distributed outside Google AI Studio (e.g., local Android Studio, CI, Play Store, F-Droid, GitHub Releases) or exclusively inside AI Studio?**
   - *What depends on the answer*: Determines the significance of `BUILD-01` (missing `debug.keystore` and Gradle Wrapper), `BUILD-03` (`isMinifyEnabled = false` on release), `BUILD-04` (committed AI Studio artifacts, `com.example` namespace, `com.aistudio.miniclient.mnsrvx` applicationId, unused Google Services/Secrets plugins), and `BUILD-05` (hardcoded English strings).

6. **Are inline audio/video playback, single-file endpoint previews, and `--pastebin` submission expected capabilities?**
   - *What depends on the answer*: Clarifies whether the external-intent-only `MEDIA` viewer (`VIEW-08`), broken single-file preview (`PROT-04`), and display-only `"Pastebin"` badge represent unmet functional requirements or intentional non-goals.

7. **Are multi-hundred-megabyte or multi-gigabyte uploads, downloads, folder archives, or PDF previews expected in normal use?**
   - *What depends on the answer*: Determines the operational impact of `XFER-02` (no foreground `Service`/`WorkManager`, non-cancellable Pass 1 SHA-256 read, 60 s upload read timeout) and `VIEW-04` (uncapped PDF cache downloads).
