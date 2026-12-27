# MiniClient Target Blueprint

The target design for the MiniClient re-implementation, and the order in which to build it.

- **App baseline:** `main` at `72a5f1b`, described by `docs/AUDIT_REPORT.md`.
- **Servers:** the `azraftaohid/miniserve` fork at `0.35.0-azraftaohid.5` (commit `12d6395`) and upstream `svenstaro/miniserve` `v0.35.0`.
- **Date:** 2026-12-23.

**How to read the IDs**

| Prefix | Meaning | Defined in |
| :--- | :--- | :--- |
| `OD-n` | Owner decision, or a suggested default the owner accepted | Section 1.1 |
| `A-n` | Assumption made in this document | Section 1.2 |
| `R-n` | Requirement | Section 2 |
| `M-n` | Major design decision | Section 3.7 |
| `B-n` | miniserve behavior the app must handle | Section 5 |
| `INV-n` | Rule that must always hold, with a test | Section 6 |
| `G-n` | Quality gate | Section 7 |
| `S-n` | Implementation step | Section 9 |
| `N-n` | Fact found in the code or server that the audit report misses or contradicts | Section 11 |

Audit findings keep their report IDs, such as `EDIT-01`. Paths starting with `src/` belong to miniserve. App file names refer to the current code at the baseline commit.

**What was tested for this document.** Claims marked **[tested]** were run on 2026-12-23 against both server versions, on throwaway loopback servers with disposable folders. The existing app code was also compiled, linted and packaged on the proposed toolchain in a scratch copy. A small throwaway app checked single Android facts on API 29 and 30 emulators; those claims are marked **[tested on device]**. The app itself has not been run on a device, so its behavior there is covered by the acceptance criteria in Section 9.

---

## 1. Decisions and Assumptions

### 1.1 Owner decisions

| ID | Decision | Source | What changes if it is wrong |
| :--- | :--- | :--- | :--- |
| `OD-1` | The app is for a small group and is published on GitHub, without advertising. | Owner | A wider audience would need store rules, translations and a privacy policy. |
| `OD-2` | The application ID is `me.azraftaohid.miniclient`. Debug builds add `.debug`, so that both can be installed side by side. | Owner | It cannot change after the first release without making everyone reinstall. |
| `OD-3` | Fresh start: no data migration from the old app, and no interim fixes to it. | Owner | S-1 would have to keep the old ID and key, and S-7 would need a migration. |
| `OD-4` | English only, a normal Gradle build, and no AI Studio support. | Accepted default | The AI Studio signing blocks and plugins removed in S-1 would have to return. |
| `OD-5` | Support the fork and upstream miniserve 0.35.0. Handle all three `--on-duplicate-files` settings, and servers without upload or delete. | Accepted default | Supporting older servers would need new contract tests and possibly parser variants. |
| `OD-6` | If the server refuses to overwrite, use the guarded replace after confirmation: upload under a temporary name, delete the original, upload under the real name, delete the temporary file. Without delete permission, offer only Save As. | Accepted default | Offering only Save As would remove S-17. |
| `OD-7` | Unsaved edits are always kept as a draft on the phone. | Accepted default | The draft storage in S-16 would not be needed, but `EDIT-03` would remain. |
| `OD-8` | Home networks, VPNs and public internet addresses are supported. Login pages in front of a server are not. | Owner, plus accepted default | Login pages would need a browser sign-in and session handling. |
| `OD-9` | Warn about a public address without HTTPS only when the user adds it or changes to it. Never repeat the warning while browsing, viewing or transferring. | Owner | A stricter policy would add a check in `ServerConnector`. |
| `OD-10` | Saved servers trust system CAs, Android's User CA store (controlled by a setting, on by default), and user-imported custom CAs (never used for external Markdown images), with strict hostname verification. Plain self-signed or otherwise untrusted certificates still use per-server TOFU approval once (stopping to ask again if changed); stale leaf pins are cleared when CA trust succeeds. | Owner (amended) | Trusting any certificate would bring back `SEC-02`. |
| `OD-11` | Passwords are encrypted on the phone and left out of backups. | Accepted default | Restoring passwords to a new phone would need a different key design. |
| `OD-12` | Transfers continue in the background and recover after the app is killed or the phone restarts. Single-file downloads resume where possible. Uploads and archives restart from zero. | Accepted default | In-app transfers only would remove S-23 and S-24. |
| `OD-13` | Offline files are not in the first version but may come later. The design must leave room for them. | Owner | Building them now would add a local index and refresh rules. See Section 3.8. |
| `OD-14` | First version: previews for single-file servers, and an explanation with "Open in browser" for folders that serve a website. After the core: audio and video playback. Not in the first version: uploading from another app's Share menu. | Accepted default | Moving the Share menu earlier would add an entry point after S-25. |
| `OD-15` | No separate pastebin screen. | Accepted default | None expected: the server's pastebin form only submits a normal upload (`src/renderer.rs:1316-1350`). |
| `OD-16` | Markdown closely matches miniserve's pages, including math, images and links. One renderer serves the viewer, the editor preview and READMEs. | Accepted default | Simpler formatting would allow a renderer without JavaScript. See `M-5`. |
| `OD-17` | The minimum version is Android 10 (API 29). | Accepted default | Android 7–9 would need a second download path and a storage permission. |
| `OD-18` | Ask before uploading a file whose name already exists in the folder. | Proposed rule, no objection | Uploads would silently replace files on `overwrite` servers (`N-2`). |
| `OD-19` | Warn before deleting an item the server identifies as a symlink. | Proposed rule, no objection | Users could destroy files outside the served folder without notice (`N-1`). |
| `OD-20` | A redirect can never switch a saved address from HTTPS to HTTP. | Proposed rule, no objection | `SEC-06` would return. |

### 1.2 Assumptions

These fill gaps in the owner decisions. Each can be changed without reworking the architecture, unless noted. The owner has reviewed and accepted `A-3` and `A-17`.

| ID | Assumption | Reason | What changes if it is wrong |
| :--- | :--- | :--- | :--- |
| `A-1` | "Public" is decided once, when an address is added or changed. Loopback, private, link-local, unique-local and `100.64.0.0/10` (used by VPNs such as Tailscale) addresses are private. A host name is private only if every address it resolves to is private. A name that does not resolve is reported as unreachable, without this question. | This follows `OD-9` literally. | A name that resolves privately at home and publicly elsewhere is not warned about later. Closing that gap would need a check on every connection, which `OD-9` rules out. |
| `A-2` | The guarded replace is confirmed once per open editor. Later saves in the same editor reuse the confirmation, unless the file changed on the server. | Default servers refuse every overwrite, so a prompt on every save would be constant. | Asking every time is a one-line change in S-19. |
| `A-3` | If the user types an address without `http://` or `https://`, the app tries HTTPS first. It falls back to HTTP only if the server presented no certificate. | This avoids sending traffic unencrypted by accident (`PROT-10`), and a bad certificate always leads to a question instead of a silent downgrade. | Someone who can block HTTPS on a private network can still cause the fallback. The saved address then shows `http://`. Only requiring people to type the scheme would prevent this. |
| `A-4` | Images hosted on other sites are not loaded in Markdown until the user taps "Load external images". | Loading them reveals that the document was opened (`SEC-04`). | Loading them automatically is a one-line change, but it reopens part of `SEC-04`. |
| `A-5` | Limits: view text up to 4 MiB (as today), edit up to 1 MiB, render Markdown up to 1 MiB, load images up to 50 MiB, and ask before previewing a PDF over 100 MiB. | Large text fields are slow, and rendering 1 MiB of Markdown took 1.2 s even on the development machine. | The limits are constants in one file. |
| `A-6` | Text that is not valid UTF-8 can be viewed but not edited. A file that is not valid UTF-8 and contains zero bytes, such as most UTF-16 text, is not shown as text. | This is the simplest rule that prevents `EDIT-06`. | Editing other encodings would extend `TextDocument`. |
| `A-7` | `targetSdk` stays at 36 while `compileSdk` is 37.1. | Targeting 37 makes local network access a runtime permission. Current libraries need 37.1 to compile. | Targeting 37 would add the `ACCESS_LOCAL_NETWORK` prompt to S-9. |
| `A-8` | Releases are signed on the owner's machine. GitHub Actions runs checks only and never holds the key. | This is the smallest exposure for the signing key. | Signing in CI would add an encrypted secret and a release job. |
| `A-9` | English text stays in Kotlin code, not string resources. | `OD-4` leaves nothing to translate. | Translating later means extracting the text first. |
| `A-10` | The README under a folder listing is cut off at a fixed height, with "Open README" for the full page. | An unlimited web view inside a scrolling list is slow and was the source of `VIEW-02`. | Showing it in full only changes the README card in S-15. |
| `A-11` | After a restart, downloads and uploads up to 25 MiB continue by themselves. Larger uploads and archives wait for a tap on a notification. | Android does not allow a `dataSync` service to start at boot, and background jobs are cut off after minutes, so a large upload would restart forever. | Android has no general way around this while the app is closed. User-initiated jobs might help on Android 14+. See `M-4`. |
| `A-12` | On Android 15+, transfers pause after 6 hours in the background. All of them continue when the app is opened. Until then, the recovery job continues what `A-11` allows. | This is a system limit on `dataSync` services. | User-initiated jobs could avoid it on Android 14+. See `M-4`. |
| `A-13` | The "Go" button for server search is removed. Typing filters the folder. | The server search matches the same names in the same folder (report Section 5, row 6), and it caused `PROT-06`. | None expected. |
| `A-14` | Two saved servers may have the same address, for example with different accounts. | This removes the silent overwrite in `VIEW-10`. | None expected. |
| `A-15` | Opening a server always starts at its saved address. The "Last path" text is removed. | The text was never acted on (`VIEW-07`). | Resuming the last folder is a small addition to S-10. |
| `A-16` | AI Studio files are deleted from the current tree but stay in git history. | The audit found no secrets in them. | Removing them from history would mean rewriting it before publishing. |
| `A-17` | On servers with `--file-external-url`, the app reads and changes files through miniserve itself, not through the external address. Copied and shared links use the external address. | miniserve still serves every file at its own path (`B-24`), so all features work and no second access path is needed. | If the external address must carry the traffic, viewing, media and downloads need a client without a password that follows redirects, plus a folder lookup for each file's address. |

---

## 2. Requirements

**Action** says how each capability relates to the current app: **Keep** (works and stays), **Complete** (exists but is broken or partial), or **Add**. Dropped items are in Section 2.2. "Row n" in the Basis column means row *n* of the capability matrix in Section 3.1 of the audit report.

### 2.1 Capabilities

| ID | Capability | Action | Target behavior | Basis | Steps |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `R-1` | Manage servers | Complete | Add, edit and delete servers with a name, address, user name and password. Deleting asks first and says how many drafts and transfers go with it. | Row 2, `VIEW-07`, `VIEW-10` | S-7, S-9 |
| `R-2` | Connect | Complete | Tell apart a folder, a single file, a website, a redirect elsewhere, a missing password, an unknown certificate and an unreachable server, with a clear message for each. | Row 2, `PROT-04`, `PROT-10`, `OD-8` | S-6, S-9 |
| `R-3` | Startup and restore | Complete | Open the last server, a chosen server or the server list. After the system kills the app, return to the same screen. | Row 1 | S-8, S-10 |
| `R-4` | Browse folders | Complete | Breadcrumbs, Up, Back and pull to refresh. Every way back to a folder restores its scroll position. | Row 3, `VIEW-06`, `N-3` | S-10 |
| `R-5` | Sort | Complete | Name, size and date, with labels that match the order. Folders first is optional. | Row 4, `PROT-01` | S-4, S-10 |
| `R-6` | Filter a folder | Complete | Filter while typing. Clearing the text always restores the full list. | Row 5, `PROT-06` | S-10 |
| `R-7` | Folder sizes | Complete | Shown only if the server calculates them. | Row 6, `PROT-07` | S-11 |
| `R-8` | New folder and delete | Complete | The list refreshes after each change. Deleting a known symlink shows a warning. | Row 7, `PROT-02`, `OD-19` | S-5, S-11 |
| `R-9` | README under a folder | Complete | Rendered with the shared renderer. File links open the viewer, and anchors scroll. | Row 8, `VIEW-02`, `OD-16` | S-15 |
| `R-10` | View text and code | Complete | Highlighting, line numbers, word wrap, copy all, and find with a match count at every supported size. | Row 10, `VIEW-03` | S-12 |
| `R-11` | View Markdown | Complete | Rendered and Source tabs. Tables, footnotes, task lists, math, images and links work. | Row 10, `VIEW-08`, `OD-16` | S-14 |
| `R-12` | View images | Keep | Pinch zoom and pan. | Row 10 | S-13 |
| `R-13` | View PDFs | Complete | Correct page proportions, visible progress, cancel, and a message when a page fails. | Row 10, `VIEW-04` | S-13 |
| `R-14` | Single files, websites and other file types | Complete | Single-file servers get a working preview and the right file name. Websites get an explanation and "Open in browser". Other types offer Download and "Open in browser". | Row 9, `OD-14` | S-6, S-13 |
| `R-15` | Create and edit text | Complete | Undo, redo, symbol bar, find and replace with counts, line numbers, word wrap setting, Markdown preview. | Row 11, `EDIT-04` | S-18, S-20 |
| `R-16` | Drafts | Add | Unsaved text survives rotation, leaving the screen, and the app being killed. | `OD-7`, `EDIT-03`, `EDIT-05` | S-16, S-18 |
| `R-17` | Save | Complete | Works for all three duplicate settings. Detects changes made by others. Uses the guarded replace or Save As when needed. | Row 11, `EDIT-01`, `OD-6` | S-16, S-17, S-19 |
| `R-18` | Upload files and photos | Complete | Multi-select from the file or photo picker. Name clashes are asked about first. | Row 12, `OD-18` | S-22, S-25 |
| `R-19` | Download files | Complete | Saved to `Downloads/MiniClient`, with Open and Share. | Row 13, `XFER-01` | S-21, S-25 |
| `R-20` | Download folders as archives | Complete | `.zip`, `.tar.gz` and `.tar` when the server offers them. Broken `.zip` and `.tar.gz` archives are reported as failed. | Row 13, `N-5` | S-21, S-25 |
| `R-21` | Background transfers | Add | Continue in the background, survive restarts, and show a notification. | `OD-12`, `XFER-02` | S-23, S-24 |
| `R-22` | Settings and theme | Keep | Startup, theme, sort defaults, folders first, word wrap, line numbers. | Row 15 | S-7, S-8 |
| `R-23` | Copy and share links | Keep | Copy or share an item's URL, exactly as the server's page links to it. The URL never contains a password. | Existing behavior, `N-8` | S-11, S-12 |
| `R-24` | Install from GitHub | Add | A signed, minified APK that anyone can build from a clean checkout. | `OD-1`, `BUILD-01`, `BUILD-03` | S-1, S-27 |
| `R-25` | Audio and video | Add, after the core | Plays in the app with seeking, including on password-protected and self-signed servers. | `OD-14`, `VIEW-08` | S-26 |

### 2.2 Dropped

| Dropped | Reason |
| :--- | :--- |
| Android 7–9 | `OD-17` |
| "Allow self-signed HTTPS" switch that trusts everything | `OD-10`, `SEC-02` |
| Pastebin and DirSize badges, "Last path" text, "Go" search button | `OD-15`, `PROT-07`, `A-15`, `A-13` |
| Preset address chips for emulators | Useful only to developers, not to the group in `OD-1` |
| Image disk cache | `SEC-04`: private images stayed on disk after a server was removed |
| AI Studio files, plugins and signing blocks | `OD-4`, `BUILD-04` |

### 2.3 Non-goals

- Offline files or sync in the first version (`OD-13`). Section 3.8 describes the room left for them.
- Login pages, single sign-on, or client certificates (`OD-8`).
- Uploading from another app's Share menu in the first version (`OD-14`).
- Renaming or moving files. miniserve has no such operation.
- Searching inside subfolders. miniserve searches one folder only.
- Translations, Google Play, F-Droid, or migration from the old app (`OD-1`, `OD-3`, `OD-4`).
- Any change to miniserve.

---

## 3. Architecture

### 3.1 Overview

One Android app module. Each screen has its own state holder. Work that must outlive a screen (saves and transfers) runs in objects owned by the application.

```text
 ui/  one ViewModel per screen
  │        │            │
  │        ▼            ▼
  │   editing/      transfers/  ◄── TransferService (foreground)
  │   drafts, save  queue, engine ◄── TransferRecoveryJob (after a kill or reboot)
  │        │            │
  ▼        ▼            ▼
 files/  the only way to read or change server content
  │
  ▼
 servers/  saved servers, passwords, connecting
  │
  ▼
 protocol/  miniserve over HTTP: requests, HTML parsing, receipts, certificates
  │
  ▼
 core/  plain Kotlin types: paths, addresses, text documents, file types

 storage/  small on-device stores, used by servers/, editing/ and transfers/
```

**Why this shape.** The current app keeps one shared viewer state and one shared editor state for all screens (`DocumentSessionCoordinator.kt:77-81`). That sharing is the common cause of `VIEW-01`, `EDIT-05` and `EDIT-08`. Giving every screen its own state removes the cause instead of adding a guard for each symptom.

### 3.2 Components

| Component | Responsibility | What would go wrong without it |
| :--- | :--- | :--- |
| `core/RemotePath` | A location inside a server as a list of decoded name segments. | Paths, action URLs and display names would be compared as strings again, which caused `PROT-02` and `PROT-08`. |
| `core/ServerAddress` | Parses what the user types, and separates scheme, host, port, path and any typed credentials. | Passwords typed into a URL would be saved in plain text (`N-8`). |
| `core/TextDocument` | Decodes bytes to text and back without loss, or reports that it cannot. | Non-UTF-8 files would be corrupted (`EDIT-06`). |
| `protocol/HttpClients` | One OkHttp client per saved server, with its password, certificate rule and redirect rule. One more client without any password, used only for external images (`A-4`). | Every caller would have to get `SEC-02`, `SEC-03` and `PROT-10` right by itself. |
| `protocol/MiniserveApi` | Every miniserve request. | Server quirks would leak into screens. |
| `protocol/ListingParser`, `ErrorPageParser` | Turn miniserve HTML into data and short messages. | Screens would show raw HTML (`PROT-05`). |
| `protocol/MutationReceipt` | Proves that miniserve itself carried out a change. | Login pages and proxies could pass as success (`PROT-03`). |
| `servers/ServerConnector` | Checks a new or changed address step by step, and returns a question or a verified server. It stores nothing. | Passwords could be sent before the certificate or redirect is checked. |
| `servers/ServerStore`, `PasswordStore` | Saved servers, and encrypted passwords in a separate file. | Passwords would be in the backup (`SEC-01`). |
| `files/RemoteFiles` | The only entry point for listings, file content, saving text, new folders, deletes and external images. Announces which folder changed. | Offline files would later have to be added to every screen (`OD-13`), and screens would miss refreshes (`PROT-02`). |
| `editing/DraftStore` | Drafts and the progress of an unfinished save. | A killed app would lose text or forget a half-finished replace. |
| `editing/DocumentSaver`, `GuardedReplace` | Save rules, independent of any screen. | Leaving the editor could cancel a save or apply it to another file (`EDIT-08`). |
| `transfers/TransferEngine` | Runs the queue, three items at a time. | The logic would be duplicated in the service and the recovery job, and could only be tested on a device. |
| `transfers/TransferService` | Keeps the engine running while the app is in the background. | Android could stop transfers at any time (`XFER-02`). |
| `transfers/TransferRecoveryJob` | Restarts unfinished work after a kill or reboot. | `OD-12` would fail, because a foreground service cannot start itself at boot. |
| `storage/JsonStore` | Reads and writes one small JSON file safely. About 25 lines on top of DataStore. | The server, password and transfer stores would each repeat the same file handling. |
| `storage/DownloadsFolder` | Creates, appends to, publishes and deletes files in `Downloads/MiniClient`. | Half-finished downloads would be visible to other apps. |
| `ui/markdown/MarkdownView` | The one renderer for Markdown. | `OD-16` requires a single renderer. |
| `AppGraph` | Creates the long-lived objects once and passes them to constructors. | Objects would be recreated on every rotation (`VIEW-05`). |

There are no interfaces with a single implementation. Tests use the real classes against `MockWebServer`, real miniserve processes and temporary folders.

### 3.3 Libraries

| Library | Version | Needed for | What would go wrong without it |
| :--- | :--- | :--- | :--- |
| Compose BOM, Material 3, Material icons | `2026.12.00` | The UI | The existing screens could not be reused. |
| Activity, Core, Lifecycle | `1.13.1`, `1.20.0`, `2.11.1` | Compose hosting, ViewModels | Same as above. |
| Navigation Compose | `2.10.2` | Screen history that survives process death | `R-3` would need custom code. |
| OkHttp | `5.5.1` | HTTP, certificates, cancellation | Everything in `protocol/` depends on it. |
| jsoup | `1.24.1` | Parsing listings | miniserve has no complete machine-readable listing (`M-2`). |
| Coroutines | `1.11.0` | Background work | Same as today. |
| kotlinx.serialization | `1.13.0` | JSON files, navigation routes | Both would need hand-written code. |
| DataStore | `1.3.0` | Safe file updates | A crash during a write could corrupt the server list. |
| markdown-it, texmath, KaTeX, footnote, task-lists, highlight.js | `15.2.1`, `1.0.0`, `0.19.1`, `4.1.0`, `2.1.1`, `11.13.0` | Markdown (bundled assets) | `OD-16` needs typeset math. All licenses are MIT, ISC or BSD, and OFL 1.1 for the KaTeX fonts. `esbuild` `0.28.2` (MIT) joins them into one script. It is only a build tool of `tools/markdown`. |
| Media3 | `1.11.2` | Audio and video, added in S-26 | `R-25` would need a custom player. |
| Test only: JUnit, `mockwebserver3`, `okhttp-tls`, coroutines-test, AndroidX Test runner and JUnit extension, Compose UI Test | `4.13.2`, `5.5.1`, `5.5.1`, `1.11.0`, `1.7.0` and `1.3.0`, Compose BOM | Gates in Section 7 | The invariants could not be checked automatically. |

**Removed:**
- **Room and KSP:** see `M-3`.
- **Coil:** only one image is ever shown at a time, and Android's `ImageDecoder` handles it. Coil's shared loader also needed the "active server" workaround in `AppContainer.kt:19-24`.
- **Unused in the current app:** `logging-interceptor`, Robolectric, Espresso, and the Google Services and Secrets plugins (`BUILD-04`).

**Not added:** Hilt, because `AppGraph` creates about a dozen objects. WorkManager, because the platform `JobScheduler` covers the one recovery job.

### 3.4 Who owns which state

| State | Owner | Survives rotation | Survives process death | In backups |
| :--- | :--- | :---: | :---: | :---: |
| Current screen and history | Navigation | Yes | Yes | No |
| Folder contents, viewer content | That screen's ViewModel | Yes | Loaded again | No |
| Scroll position | That screen's saved state | Yes | Yes | No |
| Text being edited | Editor ViewModel, copied to `DraftStore` within one second | Yes | Yes, from the draft | No |
| Progress of a save | `DocumentSaver`, with the current step in `DraftStore` | Yes | Yes | No |
| Transfer queue | `TransferEngine`, stored in `transfers.json` | Yes | Yes | No |
| Transfer speed and progress bar | `TransferEngine`, in memory | Yes | Recalculated | No |
| Saved servers | `ServerStore` (`servers.json`) | Yes | Yes | Yes |
| Passwords | `PasswordStore` (encrypted) | Yes | Yes | No |
| Settings | `SettingsStore` | Yes | Yes | Yes |

Drafts, passwords and the transfer queue are stored in `noBackupFilesDir`, which Android never backs up. Servers and settings are the only entries in the backup allowlist. PDF previews go to `cacheDir/preview`, and are deleted when the viewer closes and when the app starts.

### 3.5 Main flows

#### Connecting to a new or changed address

`ServerConnector` performs these checks in order and stops at the first one that needs the user:

1. **Parse the address.** Credentials in the URL move to the user name and password fields. Without a scheme, try HTTPS. If the server presents a certificate, stay with HTTPS, even if the certificate is not trusted. Otherwise try HTTP, where step 2 applies (`A-3`).
2. **Check for a public HTTP address.** If the name does not resolve, report the server as unreachable. If the address is public and uses HTTP, ask once (`OD-9`, `A-1`).
3. **Send a request without the password.** This reveals the certificate and any redirect before anything secret is sent.
4. **Check the certificate.** If Android does not trust it for this host name, show its fingerprint, name and dates, and ask for approval. If only the host name is wrong, say so.
5. **Follow redirects by rule.** HTTP to HTTPS on the same host updates the address. HTTPS to HTTP is refused. Another host is reported as "This address redirects to …", with "Open in browser".
6. **Send the password** if the server answers `401`.
7. **Classify the answer** as a folder, a single file or a website (Section 5.3), and return the verified server. The Servers screen then saves it.

Connecting to a saved server whose address is unchanged goes straight to the request with the password. The certificate and redirect rules still apply to every request, and a changed certificate returns to step 4.

If a saved `http://` server starts redirecting to HTTPS on the same host, the request fails with "This server now uses HTTPS", and the password is not sent to the new address. An **Update** button starts these checks for the HTTPS address and, if they succeed, updates the saved server.

#### Opening a file

1. The screen navigates with only the server ID and the path.
2. The new screen's ViewModel starts exactly one request when it is created. Rotation keeps the same ViewModel, so nothing loads twice (`VIEW-01`).
3. `RemoteFiles` reads the file with a size limit that applies while reading, not afterwards (`VIEW-11`).
4. Closing the screen cancels the request on the network (`XFER-04`).

#### Changing a folder

`RemoteFiles` performs the change, then announces the path of the affected folder. Every open folder screen for that path reloads. This covers new folders, deletes, saves and finished uploads, and it replaces the URL comparison that caused `PROT-02` and `PROT-08`.

### 3.6 Saving

#### Normal save

`DocumentSaver` runs outside the screen and identifies each save by its draft ID.

| Step | Action | Outcome |
| :-: | :--- | :--- |
| 1 | Write the draft to disk. | The text is safe before any network use. |
| 2 | Read the server's current file and list its folder. Compare the file's SHA-256 with the new text and with the version that was opened. | Already the new text: saved, and nothing is uploaded. Neither: ask to **overwrite**, **Save As**, or **view the server version** (`EDIT-10`). Missing: ask whether to create it again. |
| 3 | Upload under the real name. | `409`: go to the guarded replace, or Save As if deleting is not possible. |
| 4 | Read the file again and compare. | Matches the new text: saved. Still the old text: the server stored a renamed copy, handled below. |

**New files and Save As** check the folder for the target name first. If it exists, the question and any replacement apply to *that* file, never to the original document (`EDIT-09`).

**When the server stored a renamed copy** (`--on-duplicate-files rename`), the app looks for a file that:

- has the name miniserve would choose (`B-25`),
- was not in the listing from step 2, and
- contains exactly the uploaded bytes.

If no single file matches, the app says that the server kept the original and stored the text under another name (`EDIT-02`). Otherwise it names the copy and offers:

- **Replace the original:** the guarded replace below, starting at its step 2.
- **Keep both:** the editor continues with the copy.
- **Delete the copy:** the original stays, and the text stays as a draft.

Without delete permission, only **Keep both** is offered. If the user already confirmed a replace in this editor (`A-2`), the original is replaced without asking again.

#### Guarded replace

The user confirms first (`OD-6`, `A-2`). The temporary name is a random UUID (version 4), followed by the extension of the original name:

- **With an extension:** `<uuid><extension>`, for example `1f2e3d4c-5b6a-4978-8695-a4b3c2d1e0f9.md` for `notes.md`. The extension begins at the last dot, as in `B-25`. It is kept because server filters such as `--ignore-file` look at it.
- **Without an extension:** only `<uuid>`, for example for `Makefile`. A dot at the start does not begin an extension, so this also applies to `.gitignore`.
- **With an extension over 219 bytes:** only `<uuid>`, because common file systems allow 255 bytes for a name and the UUID takes 36.

So every file whose own name fits can be replaced. The result never starts with a dot, which miniserve would reject without `-H`. It does not show the original name. The draft on the phone records the exact temporary path before step 1, and recovery and the message about a leftover file use that.

| Step | Action | Server holds afterwards | If the app stops here |
| :-: | :--- | :--- | :--- |
| 1 | Upload the new text under the temporary name, then read it back and compare. | Original and new copy | Nothing is lost. The temporary file is removed or reused. |
| 2 | Read the original again. Stop if it changed since the user confirmed. | Original and new copy | Same as step 1. |
| 3 | Delete the original. | New copy | Resume at step 4. |
| 4 | Upload the new text under the real name, then read it back and compare. | New file and new copy | Check the real name, then resume at step 4 or 5. |
| 5 | Delete the temporary file. | New file | Remove the temporary file later. If that fails, the save still counts as successful, and the app names the leftover file. |

- The current step is written to the draft *before* each action. Recovery looks at what the server actually holds, not only at the recorded step.
- On `rename` servers, the renamed copy from the normal save serves as the temporary file, so step 1 is already done.
- If step 4 fails, the message is: "Your text is safe on the server as `<temporary name>` and on this phone", with Retry.
- The guarded replace is not offered for known symlinks or in folders without delete permission. Those get Save As.
- The file is briefly missing under its real name between steps 3 and 4. Its owner and permissions are reset by miniserve. miniserve offers no way to avoid either.
- The sequence was **[tested]** with all three duplicate settings on both server versions.

#### Leaving the editor

With unsaved changes, Back offers **Save**, **Keep draft** and **Discard**.

#### Opening the editor

Tapping Edit first checks for an earlier draft of that file and, if there is one, offers **Resume draft** or **Discard draft**. Then the app opens the editor with a draft ID, creating a new draft if needed. When Android restores the editor after killing the app, the screen's route still holds that ID, so the text returns without a question. A draft without changes is removed when the editor closes.

### 3.7 Major decisions

| ID | Decision | Basis | Strongest alternative, and why it was not chosen |
| :--- | :--- | :--- | :--- |
| `M-1` | One ViewModel per screen, and application-level objects for saves and transfers. | `VIEW-01`, `EDIT-05`, `EDIT-08`, `VIEW-06` | **Keep the shared coordinators and fix each guard.** Smaller change, but the findings share one cause, and every new feature would need new guards. |
| `M-2` | Read folders from miniserve's HTML pages. | `OD-5`, `R-4`, `R-8` | **WebDAV listings.** Structured data with exact sizes, but the server option is off by default, read-only, and does not say whether uploading or deleting is allowed (`N-4`). The HTML would still be needed. |
| `M-3` | Store data in small JSON files through DataStore. | `SEC-01`, `R-16`, `R-21` | **Room, as today.** Better for large or searchable data, but these are short lists. Room would need migrations and device-only tests, and one database file cannot be partly excluded from backups. Offline files may justify Room later. |
| `M-4` | Run transfers in a foreground service, with a `JobScheduler` job for recovery. | `OD-12`, `XFER-02` | **User-initiated data transfer jobs.** They have no 6-hour limit, but need Android 14, so Android 10–13 would still need the service. That means two ways of running the same work. **WorkManager** was ruled out because since Android 16 its long-running work counts against a job quota, so large uploads could be stopped and restarted forever. |
| `M-5` | Render Markdown in a web view, with bundled scripts and no network access. | `OD-16`, `VIEW-08`, `VIEW-09` | **A Kotlin renderer (`commonmark-java`) without JavaScript.** Smaller attack surface, but it does not typeset LaTeX, so math would need a second, native library. Showing the server's own pages was ruled out because upstream does not render files, and previews contain unsaved text. |
| `M-6` | Detect changes by reading the file again and comparing SHA-256. | `EDIT-10`, `EDIT-01` | **Compare ETags.** Uses less data, but an ETag also changes when a file is only touched, and proxies can alter it. Editable files are at most 1 MiB, and the save must read the result back anyway. |
| `M-7` | Trust system CAs, Android's User CAs (toggleable, on by default), and user-imported custom CAs (stored in `noBackupFilesDir`) for saved servers only, with per-server exact-certificate TOFU approval as fallback (automatically cleared once CA trust succeeds). | `OD-10`, `SEC-02` | **Per-server leaf approval only.** Breaks seamless certificate rotation for homelab/private CAs. **Android network security config with user CAs.** Applies to external requests too and cannot load app-imported CAs dynamically. |
| `M-8` | Each folder is its own entry in the navigation history. | `R-4`, `VIEW-06`, `N-3` | **Keep one browser screen with its own scroll cache.** Less change, but it duplicates what navigation already does, and it is where the scroll and loading defects are. |
| `M-9` | Keep one Gradle module and enforce package rules with a test. | Audit Section 6.6: two screens bypassed the layers | **One module per package.** The compiler would enforce the rules, but about eight modules add build setup for a single developer. The test catches the same imports. |
| `M-10` | Write new code in new packages, move over reusable parts, and switch in one step (S-8). | Section 8 | **Refactor in place.** Keeps every feature working throughout, but screens, coordinators and network code are tied together through one ViewModel, so each fix would touch most files. `OD-3` means nobody depends on the interim state. |

### 3.8 Room for offline files later

Nothing is built for offline files now (`OD-13`). Three choices already in this design keep the option open:

1. **Every item has a stable identity:** the server ID and `RemotePath`. A later "available offline" mark can refer to it.
2. **All reads go through `RemoteFiles`.** It could later answer from a local copy without changing any screen.
3. **The transfer engine is independent of the service, and checks ETags.** It could later refresh offline copies.

What would be added at that point: an index of marked items (probably Room, since it could hold thousands of entries), a private folder for the copies, a refresh rule, and a storage limit. `INV-8` would have to cover the copies as well.

---

## 4. Package Layout and Dependency Rules

### 4.1 Layout

```text
miniclient-android/
├── .github/workflows/check.yml
├── app/
│   ├── build.gradle.kts
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── assets/licenses/          license texts for the licenses page
│       │   ├── assets/markdown/          generated by tools/markdown, committed
│       │   ├── res/
│       │   └── java/me/azraftaohid/miniclient/
│       │       ├── MiniClientApp.kt      Application; owns AppGraph
│       │       ├── AppGraph.kt           creates long-lived objects
│       │       ├── MainActivity.kt
│       │       ├── MediaPlayers.kt       players that read through a server's own client
│       │       ├── ServerRemover.kt      deletes everything stored for a server
│       │       ├── core/
│       │       │   ├── RemotePath.kt         RemotePath, RemoteRef(serverId, path)
│       │       │   ├── ServerAddress.kt      parsing, public/private check
│       │       │   ├── TextDocument.kt       lossless decode and encode
│       │       │   ├── FileTypes.kt          viewer kind, language, MIME type
│       │       │   ├── Sorting.kt
│       │       │   ├── Limits.kt             the limits in A-5
│       │       │   └── ServerError.kt        every failure a screen can show
│       │       ├── protocol/
│       │       │   ├── HttpClients.kt        ServerAccess, client per server, eviction
│       │       │   ├── SameOriginInterceptor.kt  password and redirect rule
│       │       │   ├── ApprovedCertificate.kt    trust manager, host name rule
│       │       │   ├── CancellableCall.kt
│       │       │   ├── MiniserveApi.kt
│       │       │   ├── ListingParser.kt
│       │       │   ├── ErrorPageParser.kt
│       │       │   ├── MutationReceipt.kt
│       │       │   └── UploadBody.kt
│       │       ├── storage/
│       │       │   ├── JsonStore.kt
│       │       │   ├── SecretBox.kt          Android Keystore encryption
│       │       │   ├── SettingsStore.kt
│       │       │   └── DownloadsFolder.kt
│       │       ├── servers/
│       │       │   ├── ServerProfile.kt
│       │       │   ├── ServerStore.kt
│       │       │   ├── PasswordStore.kt
│       │       │   └── ServerConnector.kt
│       │       ├── files/
│       │       │   └── RemoteFiles.kt
│       │       ├── editing/
│       │       │   ├── DraftStore.kt
│       │       │   ├── DocumentSaver.kt
│       │       │   └── GuardedReplace.kt
│       │       ├── transfers/
│       │       │   ├── TransferQueue.kt      stored items and states
│       │       │   ├── TransferEngine.kt
│       │       │   ├── DownloadTask.kt
│       │       │   ├── ArchiveCheck.kt
│       │       │   ├── UploadTask.kt
│       │       │   ├── TransferService.kt
│       │       │   ├── TransferRecoveryJob.kt
│       │       │   └── TransferNotifications.kt
│       │       └── ui/
│       │           ├── AppNavigation.kt      routes, tabs or rail
│       │           ├── common/               dialogs, error and password prompts
│       │           ├── theme/
│       │           ├── servers/
│       │           ├── browse/
│       │           ├── viewer/               text, image, PDF, media, other
│       │           ├── markdown/             MarkdownView, link rules
│       │           ├── editor/
│       │           ├── transfers/
│       │           └── settings/             settings, open source licenses
│       ├── test/          JVM tests, same packages, plus contract/ and architecture/
│       └── androidTest/   device tests
├── docs/
├── gradle/  gradlew  gradlew.bat
├── scripts/  check.sh  check-device.sh  fetch-upstream-miniserve.sh
└── tools/markdown/  package.json  package-lock.json  build.sh
```

### 4.2 Dependency rules

Each package may use only the packages and libraries listed. Every package except `core` may also use coroutines and kotlinx.serialization. `ArchitectureTest` (`G-3`) enforces the table by reading the imports.

| Package | May use | Must not use |
| :--- | :--- | :--- |
| `core` | Kotlin and Java standard libraries, kotlinx.serialization | Android, OkHttp, any other app package |
| `protocol` | `core`, OkHttp, Okio, jsoup | Android |
| `storage` | `core`, Android, DataStore | OkHttp, jsoup |
| `servers` | `core`, `protocol`, `storage` | Android |
| `files` | `core`, `protocol`, `servers` | Android |
| `editing` | `core`, `servers`, `files`, `storage` | Android, `transfers`, `ui` |
| `transfers` | `core`, `protocol`, `servers`, `files`, `storage`, Android | `editing`, `ui` |
| `ui` | `core`, `servers`, `files`, `editing`, `transfers`, `storage.SettingsStore`, Android, Compose, Media3 | `protocol`, OkHttp, jsoup |
| Root package | Everything | Only three places may import it: `ui/AppNavigation.kt`, `TransferService` and `TransferRecoveryJob`. The first builds the ViewModels from `AppGraph`. Android creates the other two itself, so they must fetch the engine from the application object. Screens receive root-level actions, such as removing a server with `ServerRemover`, as function parameters from `AppNavigation`. Imports of the generated `R` and `BuildConfig` classes do not count. |

Four further rules:

1. **Navigation carries only IDs and paths:** a server ID, a `RemotePath` or a draft ID. Never a password, action URL or file content. The editor's route always holds a draft ID.
2. **ViewModels take plain constructor arguments**, not `SavedStateHandle`, so they can be tested on the JVM.
3. **`protocol` does not know saved servers.** `HttpClients` takes a `ServerAccess`: address, user name, password and approved certificate. `servers` builds it from its stores.
4. **`transfers` may use `protocol` directly** because it streams bytes. So may `ServerConnector`, which checks an address before it is saved, and the media data source that `AppGraph` builds (S-26). Everything else goes through `files`.

---

## 5. Server Integration

Rows marked **[tested]** were run against both server versions. The others rest on miniserve's source code or the audit report.

### 5.1 Behaviors

| ID | miniserve behavior | How the app handles it | Evidence | Test |
| :--- | :--- | :--- | :--- | :--- |
| `B-1` | `order=asc` reverses the list, so names come out Z→A. Size and date sort descending first. | One function maps the visible order to the query: name ascending sends `desc`; size and date ascending send `asc`. | `src/listing.rs:429-451`, `PROT-01` | `SortContractTest` |
| `B-2` | After a successful change, the server answers `303`, with `Location` set to the exact `Referer` it received, or `/` without one. | The app sends a `Referer` containing a random value. Only `303` with the same value is a receipt. Anything else is unconfirmed, and the app reads the folder or file to find out. | `src/file_op.rs:638-646, 741-750` **[tested]** | `ReceiptContractTest` |
| `B-3` | A delete URL names the deleted item, not its folder. | The app builds `/upload` and `/rm` URLs from `RemotePath` and refreshes the parent folder. The page's forms are used only to learn what is allowed. | `src/renderer.rs:748-757`, `PROT-02` **[tested]** | `MutationContractTest` |
| `B-4` | The first breadcrumb link always points to the server's root, including any route prefix. At the root there is no link. | This gives the root path, so subfolder addresses and prefixes are told apart. | `src/listing.rs:271-297`, `PROT-08` **[tested]** | `ListingContractTest` |
| `B-5` | Error text is plain for `/upload`, but a full HTML page for `/rm` and for any prefixed path. | `ErrorPageParser` takes the text from `div.error` and drops the status line, links and footer. | `src/errors.rs:139`, `src/renderer.rs:1376-1412`, `PROT-05` **[tested]** | `ErrorPageContractTest` |
| `B-6` | `--on-duplicate-files` is not visible to clients. `error` gives `409`; `overwrite` and `rename` both give `303`. | The app always tries a normal upload. For saves, it then reads the file back to learn what happened. File uploads can be large, so they compare headers instead (S-22). | `src/file_op.rs:155-182` **[tested]** | `SaveContractTest` |
| `B-7` | An upload without a hash that is cut off leaves a truncated file. With a hash, the server discards it. | Every upload sends `X-File-Hash` with SHA-256. This requires reading the file twice, because the header comes first. | `src/file_op.rs:292-309` **[tested]** | `UploadContractTest` |
| `B-8` | A `409` arrives before the upload body has been read. | OkHttp 5.5.1 still reads the answer while sending 60 MB. The name check before uploading makes this rare. | **[tested]** | `UploadContractTest` |
| `B-9` | File names use backslash escapes. `%22` is stored literally. | `UploadBody` writes the header itself, escaping `\` and `"`. OkHttp's helper would turn `"` into `%22` (`N-6`). | **[tested]** | `NamesContractTest` |
| `B-10` | Files support `Range` and send a strong `ETag`. Upstream ignores `If-Range` and answers `206` even if the file changed. The fork answers `200`. | When resuming, the app compares the `ETag` and `Content-Range` of the answer itself. Any difference restarts the download. | `N-7` **[tested]** | `ResumeContractTest` |
| `B-11` | An archive that fails on the server still ends as a normal `200`. A broken `.zip` is empty and a broken `.tar.gz` is cut off, but a broken `.tar` looks valid. | `.zip`: check for the end record. `.tar.gz`: decompress to the end. `.tar`: say in the menu that it cannot be checked. | `src/listing.rs:493-503`, `N-5` **[tested]** | `ArchiveContractTest` |
| `B-12` | Every file and archive response has a `Content-Disposition` header. Folder pages and viewer pages do not. | File content is accepted only with this header. This keeps folder pages, viewer pages and most login pages from being saved or edited as files. | **[tested]** for miniserve's own responses | `FileReadContractTest` |
| `B-13` | With `-C`, responses are compressed and lose their length. | Downloads, edits and size checks send `Accept-Encoding: identity`. | **[tested]** | `FileReadContractTest` |
| `B-14` | With `--viewers`, text files are served as web pages. | Reads add `?raw=true` and downloads add `?download=true`. Upstream ignores both. | `src/viewers.rs:499-515` | `FileReadContractTest` |
| `B-15` | `DirSize` answers `-` when it is off. Upstream answers `400` if the path includes the route prefix. With `--random-route`, the API address has no prefix. | The app takes the API address from `API_ROUTE` in the page, and sends the path *without* the prefix, which works on both servers. It asks for one folder first. If the answer is `-` or an error, it stops asking until the next connection. On the fork, a top-level folder with the same name as the prefix shows the size of the whole server. | `src/config.rs:255-269`, `src/main.rs:547-599`, `PROT-07` **[tested]** | `DirSizeContractTest` |
| `B-16` | Deleting a symlink deletes its target, even outside the served folder. Links are marked only with `--show-symlink-info`. | A known link gets a specific warning (`OD-19`). Without `--show-symlink-info`, the app cannot tell links from other items, so this risk remains. | `src/file_op.rs:681-733`, `N-1` **[tested]** | `MutationContractTest` |
| `B-17` | Overwriting a symlink replaces the link with a normal file. | Known symlinks offer only Save As. | **[tested]** | `SaveContractTest` |
| `B-18` | Creating a folder that already exists succeeds. | The app checks the listing first and says that the folder exists. | **[tested]** | `MutationContractTest` |
| `B-19` | Deleting something that is already gone gives `400`, not `404`. | After any failed delete, the app reloads the folder. If the item is gone, that counts as done. | **[tested]** | `MutationContractTest` |
| `B-20` | Passwords must be UTF-8. | The header is encoded as UTF-8. | `PROT-09` **[tested]** | `AuthContractTest` |
| `B-21` | Item names in the page are HTML text, where repeated spaces collapse. | Names come from the last segment of the link, decoded. | `N-6` **[tested]** | `NamesContractTest` |
| `B-22` | A request for a folder without a trailing slash gives `307` to the same path with a slash. | This tells the app whether a link in Markdown is a folder or a file. | `src/main.rs:457` **[tested]** | `ProbeContractTest` |
| `B-23` | README content in the page is unescaped for plain-text READMEs on upstream. | The app uses the page only to see that a README exists, then loads the file and renders it itself. | Report Section 5, row 18 | `ReadmeContractTest` |
| `B-24` | `--file-external-url` changes only the file links in the page, and breaks its delete forms. miniserve still serves, overwrites and deletes the files at its own paths. | The app uses its own URLs, built from `RemotePath`, as in `B-3`. The page's link is kept only for copying and sharing (`A-17`). | `src/listing.rs:369-396` **[tested]** | `ExternalUrlContractTest` |
| `B-25` | A renamed upload gets a number before its last extension: `notes-1.md`, `a.tar-1.gz`, `.env-1.local`. Without an extension it goes at the end: `Makefile-1`, `.gitignore-1`. | One function builds these names. A dot at the start does not count as the beginning of an extension. | `src/file_op.rs:162-182` **[tested]** | `SaveContractTest` |

### 5.2 Launch options

| Option | Effect on the app |
| :--- | :--- |
| `-u`, `-U`, `-R` | Upload, new folder and delete appear only where the page offers them. `-u` and `-R` can be limited to some folders, so this is checked per folder. |
| `-o` | See `B-6` and Section 3.6. |
| `--auth`, `--auth-file` | See Section 3.5. The password is asked for on `401`. |
| `--tls-cert`, `--tls-key` | See `M-7`. |
| `--route-prefix` | See `B-4`, `B-5`. |
| `--random-route` | Supported (for folder sizes, see `B-15`), but the address changes each time the server starts, so the saved server must be edited. The "not found" message says so. |
| `--directory-size` | See `B-15`. |
| `--readme` | See `B-23`. |
| `--viewers`, `--render-*` (fork) | See `B-14`. |
| `-r`, `-g`, `-z` | Archive formats are offered only if the page lists them. |
| `--file-external-url` | Everything works as on other servers. See `B-24` and `A-17`. |
| `--index`, `--spa`, `--pretty-urls` | See "website" in Section 5.3. |
| Single file | See Section 5.3. |
| `--pastebin` | Ignored (`OD-15`). |
| `-H`, `-P`, `--exclude`, `--include`, `--ignore-file` | The server already filters the list. Names starting with a dot are refused without `-H`, and the server's message is shown. |
| `-l` | Makes symlinks recognizable (`B-16`). |
| `-I` | The server answers `404`. The message says that folder listing may be turned off. |
| `-C` | See `B-13`. |
| `-m`, `-M` | The accepted types filter the file picker (`XFER-03`). |
| `-S`, `-O`, `-D` | The app always sends its own sort order. With `-D`, folders come first even if the app's setting is off. |
| `--enable-webdav` | Not used (`M-2`). |

### 5.3 Telling a folder, a file and a website apart

Request the address, and look at the response headers before reading any content:

1. **`Content-Disposition` is present:** close the response without reading it. If the type is HTML, it is a **website**: offer "Open in browser" and "Download page". Otherwise it is a **single file**, and the header gives its name (`PROT-04`).
2. **It is absent, and the type is HTML:** read the page, up to the limit.
   - A miniserve listing is a **folder**.
   - A miniserve viewer page is a **single file**. Send `HEAD` with `?raw=true` to get its real name and type.
   - Anything else is **not a miniserve page**. Offer "Open in browser".
3. **It is absent, and the type is not HTML:** it is **not a miniserve page**.

Checking headers first means that connecting to a server that shares one large file does not download it. The header combinations were **[tested]** for miniserve's own responses.

---

## 6. Invariants

These rules must hold at all times. The named tests are written in the listed steps. "JVM" tests run on any machine, "Contract" tests run against real miniserve processes, and "Device" tests need an emulator or phone.

### 6.1 Security

| ID | Rule | Test | Steps |
| :--- | :--- | :--- | :--- |
| `INV-1` | A password is never written unencrypted, and never appears in server files, the transfer queue, drafts, navigation routes, links or logs. | JVM `NoSecretsTest` scans every serialized type and file. Device `PasswordStoreTest`. | S-7, S-21 |
| `INV-2` | The password is sent only to the exact scheme, host and port of its server. | JVM `SameOriginInterceptorTest` | S-4 |
| `INV-3` | An HTTPS address is never replaced or followed by HTTP. | JVM `RedirectRulesTest` | S-4, S-6 |
| `INV-4` | An HTTPS connection to a saved server is used only if the certificate validates for that host name against Android's system CAs, Android's User CAs (when enabled), or a user-imported custom CA, or if it goes to the saved server's host and presents exactly the approved certificate. External requests (`HttpClients.external`) use system CAs only. Otherwise no request is sent. | JVM `ApprovedCertificateTest`, Contract `TlsContractTest` | S-6 |
| `INV-5` | The first request to a new or changed address contains no password. | JVM `ServerConnectorTest` | S-6 |
| `INV-6` | A public HTTP address is saved only after the user accepts it. No other screen shows this warning. | JVM `ServerConnectorTest`, `PublicAddressTest` | S-6, S-9 |
| `INV-7` | The Markdown page runs only bundled scripts and cannot reach the network by itself. Links leave the app only for `http`, `https` and `mailto`. | Device `MarkdownSecurityTest` with hostile documents | S-14 |
| `INV-8` | Deleting a server removes its password, approved certificate, drafts, transfers and previews, all copies of damaged files, and its client from memory. | JVM `ServerRemoverTest` | S-9, S-16, S-21 |
| `INV-9` | Backups contain only the server list and settings. | JVM `BackupRulesTest` compares the XML with the store locations. Manual check in S-27. | S-7 |

### 6.2 Data integrity

| ID | Rule | Test | Steps |
| :--- | :--- | :--- | :--- |
| `INV-10` | Opening a file and saving it without changes produces identical bytes. If that is not possible, the file cannot be edited. | JVM `TextDocumentTest` with random bytes, line endings and byte order marks | S-3, S-18 |
| `INV-11` | Saving is impossible until the file has loaded completely. | JVM `EditorViewModelTest` | S-18 |
| `INV-12` | The app deletes a server file only after the user confirms deleting that item, in step 3 or 5 of a guarded replace, or when the user chooses "Delete the copy" for a renamed copy that this save created. | JVM `GuardedReplaceTest` records every delete | S-11, S-17 |
| `INV-13` | At every moment of a guarded replace, the server holds a complete copy of the original or the new text, and the phone holds the draft. | JVM and Contract `GuardedReplaceTest` stop the sequence after every request | S-17 |
| `INV-14` | Success is shown only with a receipt (`B-2`) or after reading the result back. | JVM `MutationReceiptTest` with redirects, login pages and `200` answers | S-5, S-16 |
| `INV-15` | Every upload carries a SHA-256 hash. | Contract `UploadContractTest` | S-5 |
| `INV-16` | A result is applied only to the document or transfer that started it. | JVM `DocumentSaverTest` with two overlapping saves | S-16 |
| `INV-17` | Rotation loses no text. Killing the app loses at most the last second of typing. | JVM `DraftStoreTest`, Device `EditorRestoreTest` | S-16, S-18 |
| `INV-18` | The name sent to the server is exactly the name shown. | Contract `NamesContractTest` with spaces, quotes, backslashes, `%`, `+`, `#`, `&` and non-Latin text | S-4, S-5 |
| `INV-19` | Content is treated as a file only if it came from the requested address with a `Content-Disposition` header. | Contract `FileReadContractTest`, JVM `RedirectRulesTest` | S-4 |
| `INV-20` | A download is resumed only if the `ETag` and position match. Otherwise it starts again. | Contract `ResumeContractTest` | S-21 |
| `INV-21` | A download becomes visible in Downloads only when it is complete. | Contract `ArchiveContractTest`, Device `DownloadsFolderTest` | S-21 |
| `INV-22` | An upload never replaces an existing file without asking first. | JVM `UploadTaskTest` | S-22, S-25 |

`INV-22` has one unavoidable gap: a file created by someone else between the check and the end of the upload. This applies to every `--on-duplicate-files` setting, because miniserve looks for the name only when the upload begins **[tested]**.

### 6.3 Reliability

| ID | Rule | Test | Steps |
| :--- | :--- | :--- | :--- |
| `INV-23` | Opening a file sends one request for its content. | JVM `ViewerViewModelTest` counts requests | S-12 |
| `INV-24` | Cancelling, or leaving a screen, stops its network request within one second. The one exception is the first folder size of a connection, which finishes so that the next folder does not have to ask again (`B-15`). | JVM `CancellableCallTest` | S-4, S-22 |
| `INV-25` | Every transfer ends as completed, failed or cancelled, or shows why it is waiting. Nothing disappears after a restart. | JVM `TransferEngineTest`, Device `TransferRecoveryTest` | S-21, S-24 |
| `INV-26` | After a successful change, every open view of that folder is reloaded. | JVM `BrowseViewModelTest` | S-10, S-11 |
| `INV-27` | Reading a file never uses more memory than its limit, even if the server sends no length. | JVM `BoundedReadTest` | S-4 |
| `INV-28` | The order shown matches the label for every sort option. | Contract `SortContractTest` | S-4 |

---

## 7. Quality Gates

### 7.1 Setup on this machine

```bash
export JAVA_HOME=/home/coder/.jdks/jbr-21.0.11
export ANDROID_HOME=/home/coder/Android/Sdk
export PATH="$HOME/.nvm/versions/node/v24.22.2/bin:$PATH"   # Node, for tools/markdown from S-14
export MINISERVE_BINS="$HOME/project/miniserve/target/debug/miniserve:$HOME/.cache/miniclient/miniserve-0.35.0"
```

- `scripts/fetch-upstream-miniserve.sh` downloads the upstream binary to the second path and checks its SHA-256. For `aarch64-unknown-linux-musl` that is `732b1d5b30a3903580cee9ca24b2ff04ba2a5c78fa1ba6579dc5154fc431b40a`; for `x86_64-unknown-linux-musl`, `c630ee030d5d9d83c88c5cc72f43ae215b0c214d64fd7afc92244fe369af2964`.
- On this machine, `~/.gradle/init.d/ramdisk.gradle.kts` moves build output to `/mnt/fastdisk`. Use the paths that Gradle prints instead of assuming `app/build`.
- Emulators with API 29, 30 and 37 were attached when this was written. List them with `adb devices`.

### 7.2 Gates

| ID | Command | Enforces | When |
| :--- | :--- | :--- | :--- |
| `G-1` | `./gradlew :app:assembleDebug` | The app compiles. From S-8, Kotlin warnings are errors. | Every step |
| `G-2` | `./gradlew :app:testDebugUnitTest` | JVM tests for the invariants in Section 6 | Every step |
| `G-3` | `./gradlew :app:testDebugUnitTest --tests '*ArchitectureTest'` | The dependency rules in Section 4.2 | Part of `G-2` |
| `G-4` | `./gradlew :app:testDebugUnitTest --tests '*.contract.*'` | Section 5, against both real servers | Part of `G-2` |
| `G-5` | `./gradlew :app:lintDebug` | Android Lint, with warnings as errors from S-8 | Every step |
| `G-6` | `./gradlew :app:assembleRelease` | The minified build works | S-1, S-8, S-14, S-23, S-26, S-27 |
| `G-7` | `./scripts/check-device.sh <serial>` | Device tests | Steps that list it, and S-27 on API 29 and 37 |
| `G-8` | `tools/markdown/build.sh --check` | The committed Markdown assets match their sources | Every step from S-14, through `check.sh` |

**`scripts/check.sh`** runs `G-1`, `G-2`, `G-5` and, from S-14, `G-8`. It is the standard check for every step:

```bash
#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${MINISERVE_BINS:?Set MINISERVE_BINS=<fork binary>:<upstream binary>. See docs/TARGET_BLUEPRINT.md, section 7.1}"
if [ -x tools/markdown/build.sh ]; then tools/markdown/build.sh --check; fi
./gradlew --continue :app:assembleDebug :app:testDebugUnitTest :app:lintDebug "$@"
```

Extra arguments are passed on to Gradle. `AGENTS.md` Section 2 says when to run which gate.

**`scripts/check-device.sh`** runs all device tests, or one class if a second argument is given:

```bash
#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export ANDROID_SERIAL="${1:?Usage: check-device.sh <serial> [fully.qualified.TestClass]}"
./gradlew :app:connectedDebugAndroidTest ${2:+-Pandroid.testInstrumentationRunnerArguments.class="$2"}
```

**Configuration that the gates depend on:**

- **Contract tests** fail, not skip, when `MINISERVE_BINS` is missing. The variable must be declared as an input of the `Test` tasks. Otherwise Gradle reuses old results after the binary changes.
- **The test harness** passes the folder as the *first* argument. `-u` takes an optional value and would otherwise swallow the folder path **[tested]**. It binds to `127.0.0.1` and waits up to 30 seconds, because the debug binary starts slowly.
- **`testOptions.unitTests.isReturnDefaultValues = true`** keeps OkHttp from printing a stack trace in JVM tests **[tested]**.
- **Lint** disables `GradleDependency`, `NewerVersionAvailable`, `AndroidGradlePluginVersion` and `OldTargetApi`. The first three change with time, so the same commit could pass one day and fail the next. The last contradicts `A-7`. `CustomX509TrustManager` is suppressed on `ServerTrust` only, because approving one certificate (`M-7`, `INV-4`) needs a trust manager of its own. `SetJavaScriptEnabled` is suppressed on the function in `MarkdownView.kt` that creates the web view, because S-14 needs the bundled script (`M-5`, `INV-7`).

**GitHub Actions** (`check.yml`) runs `scripts/check.sh` and `G-6` on every push, on `ubuntu-latest`, with Node installed. The upstream binary comes from the fetch script. The fork binary is copied out of the public image `ghcr.io/azraftaohid/miniserve:v0.35.0-azraftaohid.5`. Its arm64 binary runs on this machine **[tested]**, and the owner runs the amd64 image on Ubuntu Server. Device tests are started by hand on the attached emulators, because Robolectric does not run on this machine (audit Section 1.4).

### 7.3 What still needs a manual check

| Rule or area | Why it cannot be fully automated | When |
| :--- | :--- | :--- |
| `INV-1`, logs | A test cannot prove that no log line ever contains a password. Search new code for `Log.` and `println`. | Every review |
| `INV-6`, "no other screen warns" | Needs a look at every new dialog. | S-9, S-27 |
| `INV-9` | A real backup and restore, using `bmgr`. | S-27 |
| `R-11`, "closely matches" | A side-by-side comparison with the fork's own page for the sample document. | S-14 |
| `A-12`, 6-hour limit | Shorten the limit with `adb shell device_config put activity_manager data_sync_fgs_timeout_duration 60000` and watch the pause. | S-23 |
| Reboot recovery | Reboot an emulator during a transfer. | S-24 |
| Touch targets, screen reader, large fonts | Accessibility Scanner finds some issues, but not all. | S-27 |
| Rules in Section 4.2 beyond imports | "Routes carry only IDs" is a design rule. | Reviews that touch navigation |

---

## 8. Keep, Restructure or Replace

- **Keep:** move to the new package with small fixes.
- **Restructure:** reuse most of the code, but change its shape.
- **Replace:** write new code. The old code is a reference for behavior only.

| Component | Verdict | Evidence and reason |
| :--- | :--- | :--- |
| `MiniserveHtmlParser.kt` | **Restructure** | The selectors match both servers (report Section 5, rows 2–4 and 9) **[tested]**. Change how names (`:83-86`) and relative paths (`:239-253`) are obtained, and drop the pastebin logic. Keep reading `API_ROUTE` (`:210-217`), but only as an address, not as a sign that folder sizes are on (`B-15`). |
| `MiniserveClient.kt` | **Replace** | Its request details are right (`?raw`, `?download`, hash header, stopping at `303`), and carry over. The redirect loop (`:402-435`), error mapping (`:438-450`), unbounded reads (`:191`), forced UTF-8 (`:202`, `:344`) and blocking calls (`XFER-04`) all change, which leaves little to keep. |
| `OkHttpClientFactory.kt` | **Replace** | Trust-all certificates (`:143-157`), loose password matching (`:123-125`) and the image loader go. Only the shared connection pool and time limits carry over. |
| `AppDatabase`, `ServerProfile`, `ServerProfileDao`, `ServerRepository` | **Replace** | Plain-text password (`ServerProfile.kt:13`), addresses treated as unique (`ServerRepository.kt:14-28`), and `M-3`. Together they are only 129 lines. |
| `SettingsRepository.kt` | **Keep** | It works and is tested. Rename it, make the default sort correct through `B-1`, and use the server's new ID type. |
| `AppContainer.kt` | **Restructure** | The idea of one manual object graph is right. Move it to the `Application` class (`VIEW-05`) and remove the "active endpoint for images". |
| `MainViewModel.kt` and the four coordinators | **Replace** | They hold the shared state behind `VIEW-01`, `EDIT-05` and `EDIT-08` (`M-1`), and the save logic behind `EDIT-01`, `EDIT-02` and `EDIT-09`. The symbol insertion and find logic in `DocumentSessionCoordinator.kt:294-366` moves to the editor. |
| `MainActivity.kt`, `NavRoutes.kt` | **Restructure** | The adaptive bar and rail (`MainActivity.kt:207-247`) stay. The routes carry action URLs, which `INV-1` and Section 4.2 forbid, and are replaced. |
| `ConnectScreen.kt` | **Restructure** | The form and server cards stay. The trust switch, collapsed password section, preset chips and one-tap delete change (`VIEW-07`, `SEC-02`). |
| `BrowserScreen.kt` | **Restructure** | The rows, breadcrumbs, sort menu and action sheet stay. The scroll handling (`:163-208`), search bar and README web view (`:1149-1258`) are replaced. Split it into files; it has 1,292 lines. |
| `ViewerScreen.kt` | **Restructure** | Keep the zoomable image and `SafePdfController` (`:684-732`), which the audit found sound. Fix the page scaling (`:711-712`). Use the existing line-by-line list (`:497-542`) for text of every size, and remove the second layout (`:543-622`). |
| `EditorScreen.kt` | **Restructure** | `TextFieldState` and its undo history are sound. Replace the per-line gutter (`:350-395`), the conflict dialog (`:464-509`) and the leave dialog. |
| `TransfersScreen.kt` | **Keep** | The filters and cards work. Add waiting states, and move Open and Share behind the ViewModel (`:212-219`). |
| `SettingsScreen.kt` | **Keep** | No findings of its own. |
| `MarkdownRenderer.kt` | **Replace** | It drops lines, ignores images and links, and cannot typeset math (`VIEW-08`, `VIEW-09`, `M-5`). |
| `SyntaxHighlighter.kt` | **Keep** | It works off the main thread up to 150,000 characters. Above that, text is shown without colors but find still works. |
| `TransferQueueCoordinator.kt` | **Replace** | The limit of three, the 100 ms progress interval and creating the file only when a transfer starts are sound, and carry over. The rest assumes everything lives in memory (`XFER-02`, `XFER-03`). |
| `DownloadSaver.kt` | **Restructure** | The `MediaStore` path (`:59-88`) stays and gains appending for resume. The `FileProvider` path (`:90-104`) is removed with Android 7–9 (`XFER-01`). |
| `FileTypeUtils.kt` | **Keep** | It covers the server's own list. Use the content type when the name says nothing (`PROT-04`). |
| `ui/theme/*` | **Keep** | Register each font once, so Android can create real bold text (`BUILD-05`). |
| Manifest, backup rules, `file_paths.xml` | **Replace** | `SEC-01`, `XFER-01`. |
| `build.gradle.kts`, version catalog | **Restructure** | S-1. The existing code compiles unchanged on the new versions **[tested]**. |
| `MiniserveProtocolTest.kt` | **Restructure** | Keep the listing sample as a fast parser test. The rest moves to the new classes' tests. |
| Launcher icon, hero image | **Keep** | Add a proper one-color icon, and move both images to `drawable-nodpi` (`BUILD-03`, `BUILD-05`). |
| `public/`, `metadata.json`, `.env.example`, template tests, `colors.xml` | **Remove** | `BUILD-04`. |

---

## 9. Implementation Sequence

**Rules for every step**

- One step is one session and at least one commit. The app must build at the end.
- Read this section's step, the sections it refers to, and the listed findings. Do not start work from later steps.
- "Standard check" means `./scripts/check.sh` with the variables from Section 7.1.
- S-1 to S-7 leave the old app working. S-8 switches to the new app, which regains its features one step at a time until S-25. The old code stays available in git history.

### Foundation

#### S-1: Toolchain, identity and cleanup
- **Scope:**
  - Use Android Gradle Plugin `9.5.3`, Kotlin `2.4.21`, and the versions in Section 3.3. Keep Room `2.8.5` with KSP `2.3.16`, and Coil `2.7.0`, until S-8.
  - Then generate the wrapper: `gradle wrapper --gradle-version 9.9.3 --distribution-type bin --gradle-distribution-sha256-sum 4f2135b741f272acc88c168a52202a0a63fceee0cd61ee753da79694cd2b1e4b`. `gradle` is not on the path here; it is at `~/.gradle/wrapper/dists/gradle-9.9.3-bin/*/gradle-9.9.3/bin/gradle`.
  - Set `namespace` and `applicationId` to `me.azraftaohid.miniclient`, `minSdk` 29, `targetSdk` 36, `compileSdk` 37.1, version `0.1.0`.
  - The old code stays in `com.example`. Refer to its activity by full name in the manifest, and change the two `R` imports (`ConnectScreen.kt`, `Type.kt`).
  - Use Android's default debug key. Read the release key from environment variables, and build an unsigned release if they are missing. Turn on minification.
  - Remove the files, plugins and dependencies listed in Sections 2.2, 3.3 and 8. Add `*.jks` and `*.keystore` to `.gitignore`.
- **Needs:** nothing.
- **Done when:** a fresh clone builds, tests and lints with only a JDK and the Android SDK installed. The versions, IDs and wrapper command were **[tested]** in a scratch copy.
- **Verify:** after committing, run the Clean check in `AGENTS.md` Section 2, with the Gradle command it gives for steps before S-2.
- **Covers:** `R-24` (part), `BUILD-01`, `BUILD-04`, `XFER-01`

#### S-2: Quality gates
- **Scope:** the three scripts in Section 7. A `MiniserveProcess` test helper that starts a server on a disposable folder, with one smoke test per binary. `ArchitectureTest` for Section 4.2, ignoring `com.example`. The lint settings, with a baseline for the old code. The GitHub Actions workflow.
- **Needs:** S-1.
- **Done when:** the standard check passes. It fails without `MINISERVE_BINS`. It fails when a file in `core` imports OkHttp (try it, then undo). Every command in the workflow file passes locally. The workflow itself is confirmed when the owner first pushes; this step does not require a push.
- **Verify:** `./scripts/check.sh` and `env -u MINISERVE_BINS ./scripts/check.sh; test $? -ne 0`
- **Covers:** `BUILD-02` (part)

#### S-3: Core types
- **Scope:** everything in `core/`. Copy `FileTypeUtils` into `FileTypes` and adapt it without Android imports. The old app keeps its own copy until S-8. `TextDocument` accepts strict UTF-8 only, remembers a byte order mark, and converts CRLF only when every line uses it.
- **Needs:** S-2.
- **Done when:**
  - `RemotePath` rejects empty segments, `.`, `..`, `/` and NUL, and round-trips every name in `INV-18`.
  - `ServerAddress` moves `user:password@` out of the URL, and classifies the ranges in `A-1`, including IPv6.
  - 10,000 random byte arrays either round-trip exactly or are reported as not editable.
- **Verify:** `./gradlew :app:testDebugUnitTest --tests '*.core.*' && ./scripts/check.sh`
- **Covers:** `INV-10`, `EDIT-06` (part), `PROT-08` (part)

#### S-4: Reading from the server
- **Scope:** `HttpClients`, `SameOriginInterceptor`, `CancellableCall`, `ListingParser`, `ErrorPageParser`, and the read half of `MiniserveApi`: listing, file text and bytes with limits, `HEAD`, folder size. Turn off OkHttp's own redirects. The interceptor adds the password and follows up to five same-address redirects, for `GET` and `HEAD` only. A redirect from HTTP to HTTPS on the same host is returned as its own error, "now uses HTTPS" (Section 3.5).
- **Needs:** S-3.
- **Done when:** the contract tests for `B-1`, `B-4`, `B-5`, `B-12` to `B-15` and `B-20` to `B-22` pass on both servers. A redirect to another host is returned as an error, and that host receives no request.
- **Verify:** `./gradlew :app:testDebugUnitTest --tests '*.protocol.*' --tests '*.contract.*' && ./scripts/check.sh`
- **Covers:** `R-5` (part), `INV-2`, `INV-3` (part), `INV-18` (part), `INV-19`, `INV-24` (part), `INV-27`, `INV-28`

#### S-5: Changing things on the server
- **Scope:** `MutationReceipt`, `UploadBody`, and upload, new folder and delete in `MiniserveApi`. Changes never follow redirects. Waiting time after an upload is five minutes, because the server may copy the file between disks.
- **Needs:** S-4.
- **Done when:** the contract tests for `B-2`, `B-3`, `B-7` to `B-9`, `B-16`, `B-18`, `B-19` and `B-24` pass. A `302` to a page that answers `200` is reported as not confirmed.
- **Verify:** `./gradlew :app:testDebugUnitTest --tests '*Mutation*' --tests '*Receipt*' --tests '*Upload*' --tests '*Names*' --tests '*ExternalUrl*' && ./scripts/check.sh`
- **Covers:** `R-8` (part), `INV-14` (part), `INV-15`, `INV-18`

#### S-6: Connecting safely
- **Scope:**
  - `ApprovedCertificate` and `ServerConnector`, as described in Sections 3.5 and 5.3. The connector returns a question or a verified server, stores nothing, and has no UI.
  - **When to fall back to HTTP:** the certificate check records whether it received a certificate. If it did, never fall back. Do not decide by exception type: on Android, speaking HTTPS to a plain HTTP server gives the same `SSLHandshakeException` as an untrusted certificate **[tested on device]**.
  - **Approved certificates:** accept the certificate and skip the host name check only if the host is the saved server's host *and* the certificate is identical. In all other cases, both Android's certificate check and OkHttp's normal host name check apply. A trusted certificate for the wrong host name can be approved in the same way **[tested on device]**.
  - Do not add domain-specific rules to the Android network security configuration, because they break custom certificate checks. Unencrypted traffic stays allowed in the manifest, since Android cannot limit it to private networks.
- **Needs:** S-5.
- **Done when:** tests cover every outcome in `R-2`, including an unknown certificate, a changed certificate, a wrong host name, HTTP to HTTPS, HTTPS to HTTP, another host, a public HTTP address, and a name that does not resolve. Without a scheme, a self-signed server leads to the certificate question, and a plain HTTP server connects. A test server confirms that the first request carries no password.
- **Verify:** `./gradlew :app:testDebugUnitTest --tests '*ServerConnector*' --tests '*Certificate*' --tests '*Tls*' --tests '*Probe*' && ./scripts/check.sh`
- **Covers:** `R-2` (part), `R-14` (part), `INV-3`, `INV-4`, `INV-5`, `INV-6` (part)

#### S-7: Storage
- **Scope:** `JsonStore`, `SecretBox` (AES-GCM with an Android Keystore key), `ServerStore`, `PasswordStore`, `SettingsStore`, and both backup rule files as allowlists. If a password cannot be decrypted, treat it as missing.
- **Needs:** S-3.
- **Done when:** the password file contains no readable password on API 29 and 37. A damaged server file is copied to `noBackupFilesDir/damaged/`, and then produces an empty list. The copy must be made inside DataStore's corruption handler, because DataStore overwrites the file right after it **[tested]**. `BackupRulesTest` passes.
- **Verify:** `./scripts/check.sh && ./scripts/check-device.sh <serial> me.azraftaohid.miniclient.servers.PasswordStoreTest`
- **Covers:** `R-1` (part), `R-22` (part), `INV-1` (part), `INV-9`

### Switching over

#### S-8: New app shell
- **Scope:** `MiniClientApp`, `AppGraph`, `MainActivity`, navigation with the bar and rail, the theme with font and icon fixes, and the settings screen. Servers, Browse and Transfers are simple placeholder screens. Delete `com.example`, Room, KSP, Coil and the lint baseline. Turn on Kotlin and lint warnings as errors.
- **Needs:** S-7.
- **Done when:** the app starts on API 29 and 37. Settings and the selected tab survive rotation and `adb shell am kill`. Rotating creates no second `AppGraph`.
- **Verify:** `./scripts/check.sh && ./gradlew :app:assembleRelease && ./scripts/check-device.sh <serial> me.azraftaohid.miniclient.ui.ShellTest`
- **Covers:** `R-3` (part), `R-22`

#### S-9: Servers screen
- **Scope:** the server list, the add and edit form, and the dialogs for each question from `ServerConnector`: certificate, changed certificate, public HTTP, password. A shared password prompt with the password keyboard. `ServerRemover` with a confirmation. A successful connection shows a placeholder with the server's name and what was found (folder, file or website).
- **Needs:** S-6, S-8.
- **Done when:**
  - Every outcome in `R-2` has a clear message, checked with `MockWebServer`.
  - Editing a server with a password shows the password section. Two servers can share an address.
  - The public HTTP question appears when adding or changing such an address, and not when connecting again.
- **Verify:** `./gradlew :app:testDebugUnitTest --tests '*ServersViewModel*' --tests '*ServerRemover*' && ./scripts/check.sh`
- **Covers:** `R-1`, `R-2`, `INV-6`, `INV-8` (part)

### Browsing and viewing

#### S-10: Folder screen
- **Scope:** `RemoteFiles` for listings, and the folder screen: rows, breadcrumbs, Up, pull to refresh, sort menu, filter, error states including "now uses HTTPS" with its Update button, and the cards for websites and single files. Each folder is one navigation entry. Tapping an ancestor returns to its entry if it is in the history. Startup behavior opens the right server.
- **Needs:** S-9.
- **Done when:** returning to a folder through Back, Up or a breadcrumb restores its scroll position. Clearing the filter always shows everything. Tapping Browse at the root scrolls to the top without a request. After `am kill`, the same folder opens.
- **Verify:** `./gradlew :app:testDebugUnitTest --tests '*BrowseViewModel*' && ./scripts/check.sh && ./scripts/check-device.sh <serial> me.azraftaohid.miniclient.ui.browse.BrowseTest`
- **Covers:** `R-3`, `R-4`, `R-5`, `R-6`, `INV-26` (part)

#### S-11: Folder actions
- **Scope:** new folder, delete with the symlink warning, folder sizes, copy link, and reloading affected folders. `RemoteFiles` gains new folders, deletes and the folder announcements.
- **Needs:** S-10.
- **Done when:** after a delete, the item disappears without a manual refresh, including on subfolder addresses and prefixed servers. A server without `--directory-size` receives one size request per connection.
- **Verify:** `./gradlew :app:testDebugUnitTest --tests '*BrowseViewModel*' --tests '*DirSize*' && ./scripts/check.sh`
- **Covers:** `R-7`, `R-8`, `R-23` (part), `INV-12` (part), `INV-26`

#### S-12: Viewer for text and code
- **Scope:** the viewer screen and its ViewModel, the line-by-line text view, find with match count and next/previous, wrap, copy all, and share link. `RemoteFiles` gains file reads with limits. Share link looks up the item's link in its folder when tapped. Selecting text by touch works for the lines on screen; Copy all covers the rest.
- **Needs:** S-10.
- **Done when:** a delayed test server receives exactly one content request, also after rotation. Find works in a 4 MiB file. That file scrolls on the API 29 device without a "not responding" dialog.
- **Verify:** `./gradlew :app:testDebugUnitTest --tests '*ViewerViewModel*' && ./scripts/check.sh && ./scripts/check-device.sh <serial> me.azraftaohid.miniclient.ui.viewer.TextViewTest`
- **Covers:** `R-10`, `R-23`, `INV-23`

#### S-13: Images, PDFs and other files
- **Scope:** images through `ImageDecoder`, scaled to at most 4096 pixels per side. PDFs with progress, cancel, uniform scaling and a page error message. The card for other types. Previews for single-file servers. Preview cleanup.
- **Needs:** S-12.
- **Done when:** a very wide and a very tall PDF page keep their proportions. Closing the viewer leaves `cacheDir/preview` empty. A single-file server with a PDF previews it under its real name.
- **Verify:** `./scripts/check.sh && ./scripts/check-device.sh <serial> me.azraftaohid.miniclient.ui.viewer.MediaViewTest`
- **Covers:** `R-12`, `R-13`, `R-14`

#### S-14: Markdown
- **Scope:**
  - `tools/markdown` builds one script from the libraries in Section 3.3. HTML in documents is removed, except `<br>`, exactly as miniserve does **[tested]**. Headings get IDs.
  - Math uses texmath with the `dollars`, `brackets` and `gitlab` delimiters. Its default covers only `$`, but the fork also supports `\(…\)`, `\[…\]` and `math` code blocks. With these settings, "$50 and $10" stays plain text **[tested]**.
  - The text enters the page through `evaluateJavascript`, as a JSON string passed to the bundled script. Nothing is inserted as inline script.
  - `MarkdownView` answers *every* request itself, under `https://miniclient.invalid`: bundled files, images from the same server, external images after a tap, and nothing else.
  - The page has a strict content policy (`default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; font-src 'self'; img-src 'self'`), no JavaScript interface, and no file or content access.
  - Because of `img-src 'self'`, the web view blocks other image addresses before the app sees the request **[tested on device]**. The bundled script therefore rewrites *every* image address to `https://miniclient.invalid/img?u=…`, and the app decides there. Images from the same server use its own client. Images from other sites load only after the tap, through the client without a password. Both must be image types within the limit in `A-5`.
  - A crashed web view process is recreated instead of closing the app.
  - Links: anchors scroll, server links open the viewer or folder (`B-22`), and `http`, `https` and `mailto` open externally. Everything else is ignored with a message.
- **Needs:** S-13.
- **Done when:** the sample document matches the fork's own page side by side. The hostile documents in `MarkdownSecurityTest` (scripts, `intent:` links, tracking images, style injection) cause no request and no action. An image with a full address on the same server loads. One on another site loads only after the tap, and that request carries no password.
- **Verify:** `./scripts/check.sh && ./gradlew :app:assembleRelease && ./scripts/check-device.sh <serial> me.azraftaohid.miniclient.ui.markdown.MarkdownSecurityTest`
- **Covers:** `R-11`, `INV-7`

#### S-15: README card
- **Scope:** the README card under the folder list, using `MarkdownView` with a fixed maximum height and "Open README". Plain-text READMEs are shown as plain text.
- **Needs:** S-11, S-14.
- **Done when:** typing in the filter does not reload the card. A file link opens the viewer. The contract test for `B-23` passes, and both servers show the same result.
- **Verify:** `./gradlew :app:testDebugUnitTest --tests '*Readme*' && ./scripts/check.sh && ./scripts/check-device.sh <serial> me.azraftaohid.miniclient.ui.browse.ReadmeCardTest`
- **Covers:** `R-9`

### Editing

#### S-16: Drafts and normal saves
- **Scope:** `DraftStore` (one folder per draft, replaced atomically) and `DocumentSaver` for the normal save in Section 3.6. `RemoteFiles` gains saving text. No UI.
- **Needs:** S-7, S-11, S-12.
- **Done when:** the contract tests for `B-6`, `B-17` and `B-25` pass: saving works on all three duplicate settings, and stops with a question where Section 3.6 says so. Saving text the server already has uploads nothing. Two overlapping saves never affect each other. An unrelated `report-final.txt` is never mistaken for a renamed `report.txt`. Deleting a server deletes its drafts.
- **Verify:** `./gradlew :app:testDebugUnitTest --tests '*.editing.*' --tests '*SaveContract*' && ./scripts/check.sh`
- **Covers:** `R-16` (part), `R-17` (part), `INV-8` (part), `INV-14`, `INV-16`, `INV-17` (part)

#### S-17: Guarded replace
- **Scope:** `GuardedReplace` with its recorded steps and recovery. No UI.
- **Needs:** S-16.
- **Done when:** a test stops the sequence before and after every request, on both servers and all three settings, also for `Makefile` and `.gitignore`, then recovers. In every case the new text is on the server, and no other file was deleted. A change by someone else before step 3 stops the sequence with the original intact.
- **Verify:** `./gradlew :app:testDebugUnitTest --tests '*GuardedReplace*' && ./scripts/check.sh`
- **Covers:** `R-17` (part), `INV-12`, `INV-13`

#### S-18: Editor screen
- **Scope:** open and create files, `TextFieldState`, undo and redo, draft writing, the draft question and draft ID in Section 3.6, Save for the simple case, the leave dialog, and a gutter that draws only visible line numbers. Files over 1 MiB or in another encoding open read-only with an explanation.
- **Needs:** S-12, S-16.
- **Done when:** the three rotation cases in `EDIT-05` keep their text. After `am kill`, the text returns without a question. Opening the same file from its folder does ask. Save stays disabled after a failed load. Typing in a 1 MiB file with 20,000 lines causes no "not responding" dialog on API 29.
- **Verify:** `./gradlew :app:testDebugUnitTest --tests '*EditorViewModel*' && ./scripts/check.sh && ./scripts/check-device.sh <serial> me.azraftaohid.miniclient.ui.editor.EditorRestoreTest`
- **Covers:** `R-15` (part), `R-16`, `INV-10`, `INV-11`, `INV-17`

#### S-19: Save questions and recovery
- **Scope:** dialogs for "changed on the server", "server does not overwrite", "stored under another name", "name already exists" and Save As. A notice for an interrupted replace, with Continue. Known symlinks offer only Save As.
- **Needs:** S-17, S-18.
- **Done when:** after Save As to `b.txt` finds an existing file, Replace affects only `b.txt`. A second save in the same editor does not ask again, unless the file changed. On a `rename` server, all three choices for the copy work. Killing the app during a replace leads to the notice at the next start.
- **Verify:** `./gradlew :app:testDebugUnitTest --tests '*EditorViewModel*' --tests '*SaveQuestions*' && ./scripts/check.sh`
- **Covers:** `R-17`

#### S-20: Editor tools
- **Scope:** symbol bar, find and replace with counts and optional case matching, the word wrap setting, and the Markdown preview through `MarkdownView`, updated after a pause in typing.
- **Needs:** S-14, S-18.
- **Done when:** Replace all reports the number of replacements, and undoes in one step. The preview matches the viewer for the same text.
- **Verify:** `./gradlew :app:testDebugUnitTest --tests '*FindReplace*' --tests '*SymbolBar*' && ./scripts/check.sh`
- **Covers:** `R-15`

### Transfers

#### S-21: Transfer engine and downloads
- **Scope:** `TransferQueue`, `TransferEngine`, `DownloadTask`, `ArchiveCheck`, `DownloadsFolder`. Queue entries store the server ID and path, never a password or URL. A network failure retries after 2, 4, 8 and up to 60 seconds. After five failures without progress, the item waits for the network. If Android refuses to create the file, the item fails with that reason.
  To resume, `DownloadsFolder` takes the length from the open file (`ParcelFileDescriptor.statSize`), because MediaStore's `SIZE` column stays empty for unfinished files. It opens the file with `rw`, then moves to the end to continue, or cuts it to zero to restart **[tested on device]**. If Android has removed the unfinished file, it creates a new one.
- **Needs:** S-5, S-7.
- **Done when:** the contract tests for `B-10` and `B-11` pass: an interrupted download resumes on both servers and restarts if the file changed, and an archive of a folder with a broken symlink fails for `.zip` and `.tar.gz`. Archives get their proper MIME type. Rebuilding the engine from its file restores the queue.
- **Verify:** `./gradlew :app:testDebugUnitTest --tests '*.transfers.*' --tests '*ResumeContract*' --tests '*ArchiveContract*' && ./scripts/check.sh && ./scripts/check-device.sh <serial> me.azraftaohid.miniclient.storage.DownloadsFolderTest`
- **Covers:** `R-19` (part), `R-20` (part), `INV-1`, `INV-8`, `INV-20`, `INV-21`, `INV-25` (part)

#### S-22: Uploads
- **Scope:**
  - `UploadTask`: keep access to the chosen file across restarts, hash with visible progress and working cancel, check for the name, upload, confirm.
  - **Existing name:** the choices are **Keep both** (the app picks a free name), **Replace** and **Skip**. Replace never deletes: on a server that refuses it, the item fails with an explanation.
  - **Confirming:** the app never downloads the file again to check it. For a free name, the receipt is enough, because the server has verified the hash. For **Replace**, compare `HEAD` before and after the upload. A changed `ETag` with the right length means replaced. An unchanged `ETag` means that the server kept the original and renamed the upload.
  - **After a lost connection:** use the same `HEAD` comparison and a new folder listing to see whether the file arrived, before sending it again.
- **Needs:** S-11, S-21.
- **Done when:** cancelling during hashing stops within one second. No partial file is left on the server. "Replace" on a `rename` server reports that the original was kept. A test server confirms that no uploaded file is downloaded again.
- **Verify:** `./gradlew :app:testDebugUnitTest --tests '*UploadTask*' --tests '*UploadContract*' && ./scripts/check.sh`
- **Covers:** `R-18` (part), `INV-22` (part), `INV-24`

#### S-23: Background service
- **Scope:** `TransferService` as a `dataSync` foreground service, started while the app is visible. Permissions: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS` and `WAKE_LOCK`. One notification with progress and Cancel. The notification permission is requested at the first transfer, and transfers still work without it. A wake lock only while items run. When Android ends the service, items wait instead of failing.
- **Needs:** S-22.
- **Done when:** a 500 MB transfer finishes with the screen off on API 29 and 37. With the limit shortened as in Section 7.3, transfers pause and continue when the app opens.
- **Verify:** `./scripts/check.sh && ./gradlew :app:assembleRelease && ./scripts/check-device.sh <serial> me.azraftaohid.miniclient.transfers.TransferServiceTest`
- **Covers:** `R-21` (part)

#### S-24: Recovery after a kill or reboot
- **Scope:** `TransferRecoveryJob`, repeated every 15 minutes and kept across reboots (this needs the `RECEIVE_BOOT_COMPLETED` permission), but only while unfinished items exist. It applies `A-11`, and shows one notification for items that need a tap. The network requirement must not demand internet access, because a home network may have none: use a request without the internet capability that also allows VPNs.
- **Needs:** S-23.
- **Done when:** after killing the process, or rebooting an emulator, a download completes without opening the app. A 200 MB upload shows the notification, and a tap continues it.
- **Verify:** `./scripts/check.sh && ./scripts/check-device.sh <serial> me.azraftaohid.miniclient.transfers.TransferRecoveryTest`, then run the job by hand with `adb shell cmd jobscheduler run -f me.azraftaohid.miniclient.debug <job id>`
- **Covers:** `R-21`, `INV-25`

#### S-25: Transfers screen and entry points
- **Scope:** the transfers screen with waiting reasons, Open, Share, Retry and Clear. Download and archive actions in folders and the viewer. The file and photo pickers, filtered by the server's accepted types. `-M` may contain file extensions, which the file picker does not understand. Convert them to MIME types, and show all files if any entry cannot be converted: Android 10 knows `.md`, but not `.kt` or `.yaml` **[tested on device]**. Hide the photo picker if neither images nor videos are accepted, and limit it to the accepted kind if only one is. The question for existing names, with "apply to all".
- **Needs:** S-11, S-13, S-22, S-23.
- **Done when:** selecting ten files, three of which exist, asks one question. The folder reloads after each finished upload, only if it is the one uploaded to. `.tar` says that it cannot be checked.
- **Verify:** `./gradlew :app:testDebugUnitTest --tests '*TransfersViewModel*' --tests '*UploadNames*' && ./scripts/check.sh && ./scripts/check-device.sh <serial> me.azraftaohid.miniclient.ui.transfers.TransferFlowTest`
- **Covers:** `R-18`, `R-19`, `R-20`, `INV-22`

### Completion

#### S-26: Audio and video
- **Scope:** a Media3 player in the viewer that reads through the server's own HTTP client, so passwords and approved certificates apply. `AppGraph` builds the player's data source and passes it to the viewer, so `ui/` does not import OkHttp. Playback stops when the viewer closes.
- **Needs:** S-13.
- **Done when:** video plays and seeks on a server with a password and a self-signed certificate.
- **Verify:** `./scripts/check.sh && ./gradlew :app:assembleRelease && ./scripts/check-device.sh <serial> me.azraftaohid.miniclient.ui.viewer.PlaybackTest`
- **Covers:** `R-25`

#### S-27: First release
- **Scope:** the manual checks in Section 7.3. Touch targets of at least 48 dp. An "Open source licenses" page, which the bundled libraries and fonts require. A `README.md` with screenshots, supported servers, the limits in `A-11` and `A-12`, and how to verify the APK's checksum. A signed APK.
- **Needs:** S-1 to S-25. S-26 can follow in a later release.
- **Done when:** all device tests pass on API 29 and 37. The signed release build completes this path on a device: add a server, edit a file, replace it, upload, download, reboot. The release is a draft on GitHub for the owner to publish.
- **Verify:**
  ```bash
  ./scripts/check.sh && ./gradlew :app:assembleRelease
  ./scripts/check-device.sh <API 29 serial> && ./scripts/check-device.sh <API 37 serial>
  "$ANDROID_HOME"/build-tools/36.0.0/apksigner verify --print-certs <APK path printed by Gradle>
  ```
- **Covers:** `R-24`

> **Signing key:** create it before S-27, keep it out of the repository, and back it up in two places. Without it, no update can be installed over an existing copy.

---

## 10. Traceability

### 10.1 Critical, High and Medium findings

| Finding | Severity | Resolved by | How |
| :--- | :--- | :--- | :--- |
| `EDIT-01` | Critical | Section 3.6, S-16, S-17, S-19 | A complete copy exists on the server and phone at every moment (`INV-13`). |
| `SEC-01` | Critical | Section 3.4, S-7 | Passwords are encrypted and stored outside backups (`INV-1`, `INV-9`). |
| `PROT-01` | High | `B-1`, S-4, S-10 | One tested mapping between labels and queries (`INV-28`). |
| `PROT-02` | High | `B-3`, S-5, S-11 | The parent folder is known from the path, and is announced (`INV-26`). |
| `PROT-03` | High | `B-2`, S-5 | Changes never follow redirects and need a receipt (`INV-14`). |
| `EDIT-05` | High | `M-1`, S-16, S-18 | The editor keeps its own state, backed by a draft (`INV-17`). |
| `EDIT-06` | High | `A-6`, S-3, S-18 | Only text that round-trips exactly can be edited (`INV-10`). |
| `XFER-01` | High | `OD-17`, S-1, S-21 | Android 7–9 is dropped, and the broken fallback is removed. If Android refuses to create a file, the item fails with a clear reason. |
| `SEC-02` | High | `M-7`, S-6, S-9 | One exact certificate is approved per server (`INV-4`). |
| `PROT-04` | Medium | Section 5.3, S-6, S-13 | The name and type come from the response headers. |
| `PROT-05` | Medium | `B-5`, S-4 | Only the message is taken from error pages. |
| `PROT-06` | Medium | `A-13`, S-10 | Server search is removed, and filtering happens in the app. |
| `PROT-07` | Medium | `B-15`, S-11 | One test request per connection, and no badge. |
| `PROT-08` | Medium | `B-4`, S-3, S-4, S-11 | The server root is read from the breadcrumbs. |
| `PROT-10` | Medium | Section 3.5, S-6 | The address is upgraded to HTTPS before the password is sent. |
| `EDIT-02` | Medium | Section 3.6, S-16 | A renamed copy must match by name pattern and content, and the viewer reads from the server again. |
| `EDIT-03` | Medium | `OD-7`, S-16, S-18 | Drafts on disk (`INV-17`). |
| `EDIT-07` | Medium | S-18 | Saving requires a completed load (`INV-11`). |
| `EDIT-08` | Medium | `M-1`, S-16 | Saves are identified by draft, not by the open screen (`INV-16`). |
| `EDIT-09` | Medium | Section 3.6, S-19 | Replace applies to the file that caused the question. |
| `XFER-02` | Medium | `M-4`, S-22, S-23, S-24 | Foreground service, stored queue, cancellable hashing, longer upload wait. |
| `VIEW-01` | Medium | `M-1`, S-12, S-18 | One request per opened screen (`INV-23`). |
| `VIEW-02` | Medium | S-14, S-15 | A stable card, the shared renderer and link rules. |
| `VIEW-03` | Medium | S-12, S-18 | One line-by-line view for all sizes, and a gutter that draws only visible numbers. |
| `VIEW-04` | Medium | S-13 | Progress, cancel, a size question, cleanup, uniform scaling and error messages. |
| `VIEW-09` | Medium | `M-5`, `A-5`, S-14 | The web engine lays out the page. Above 1 MiB, Source is shown first. |
| `SEC-03` | Medium | S-4, S-6, S-9, and partly accepted | Exact address matching (`INV-2`) and removal from memory (`INV-8`). **Accepted:** unencrypted HTTP stays allowed for all hosts in the manifest, because Android cannot limit it to private networks. The question in `OD-9` replaces that control. |
| `SEC-04` | Medium | S-13, S-14, `A-4` | No image cache, previews deleted on close, no page network access, and only three link types (`INV-7`, `INV-8`). |
| `BUILD-01` | Medium | S-1 | Wrapper and default debug key. |
| `BUILD-02` | Medium | S-2, Section 6 | Every invariant has a named test, run against real servers where the server matters. |

### 10.2 Low findings

| Finding | Resolved by |
| :--- | :--- |
| `PROT-09` | `B-20`, S-4 |
| `EDIT-04` | S-20 |
| `EDIT-10` | `M-6`, S-16, S-19 |
| `XFER-03` | S-21, S-25 |
| `XFER-04` | S-4 (`INV-24`) |
| `VIEW-05` | S-8 |
| `VIEW-06` | `M-1`, `M-8`, S-10 |
| `VIEW-07` | S-9, `A-15` |
| `VIEW-08` | S-14, S-26 |
| `VIEW-10` | `A-14`, S-9 |
| `VIEW-11` | S-4 (`INV-27`) |
| `SEC-05` | S-9 |
| `SEC-06` | `OD-20`, S-6 (`INV-3`) |
| `BUILD-03` | S-1, S-8 |
| `BUILD-04` | S-1, S-8 |
| `BUILD-05` | Fonts and icons: S-8. Touch targets: S-27. **Accepted:** text stays in code (`A-9`). |

---

## 11. Discrepancies and New Facts

The audit report was not edited.

### 11.1 The report and the code disagree

| ID | Report | Code |
| :--- | :--- | :--- |
| `N-3` | Section 3.1, row 3 says that tapping a breadcrumb restores the scroll position. | It returns to the top (`BrowserScreen.kt:449`, `BrowserCoordinator.kt:128-137`). Only Back and Up restore it (`BrowserCoordinator.kt:218-231`). |

### 11.2 Not in the report

| ID | Fact | Evidence |
| :--- | :--- | :--- |
| `N-1` | Deleting a symlink deletes its target, even outside the served folder, and leaves the dangling link behind. The app never warns about this. | `src/file_op.rs:681-733`, `BrowserScreen.kt:771-796` **[tested]** |
| `N-2` | Ordinary uploads do not check for existing names. An `overwrite` server silently replaces the file. A default server refuses, and Retry repeats the same failure. | `TransferQueueCoordinator.kt:140-174, 408-416` |
| `N-4` | Both servers offer read-only WebDAV with `--enable-webdav`. | `src/main.rs:498-524` |
| `N-5` | A folder archive that fails on the server arrives as a complete `200` response. On a server without path filters, one broken symlink in the folder is enough. The current app's code marks such downloads as completed. | `src/listing.rs:493-503`, `TransferQueueCoordinator.kt:240-251` **[tested]** |
| `N-6` | Editing a file whose name contains `"` or repeated spaces saves to a *different* file. `q"x.txt` becomes `q%22x.txt`, and `a␣␣b.txt` becomes `a␣b.txt`. The current app then reports success. | `MiniserveClient.kt:309`, `MiniserveHtmlParser.kt:83-86`. **[tested]** with the current app's own classes, against upstream. |
| `N-7` | Upstream 0.35.0 ignores `If-Range`, so a resumed download could join two versions of a file. | `actix-files` `0.6.10` **[tested]** |
| `N-8` | A password typed into the address (`http://user:password@host`) is kept in the saved address, in plain text. It is also shown on the server card. | `MiniserveClient.kt:453-470` **[tested]**, `ConnectScreen.kt:584` |

`N-5` and `N-6` are data-integrity defects in the current app. `OD-3` rules out interim fixes, so until the new version is ready:

- Do not edit files with such names in the current app.
- Open downloaded archives to check them before relying on them.
- Avoid **Replace** in the current editor (`EDIT-01`).

### 11.3 Report limits that no longer apply

- The report says that only an API 37 emulator was available. API 29 and 30 emulators are now attached as well, so the new minimum version can be tested directly.
- The report could not build a release APK, because the signing key was missing. With S-1's settings, the current code produces an unsigned, minified APK of 5.4 MB **[tested]**.
