# MiniClient for Android

A single-module (`:app`) Kotlin/Compose client for browsing, viewing, editing, uploading and downloading files served by miniserve. It supports the `azraftaohid/miniserve` fork (`0.35.0-azraftaohid.5`) and upstream `v0.35.0`.

The app is being rewritten in 27 steps (`S-1` to `S-27`).

- **Target:** package `me.azraftaohid.miniclient`, `minSdk` 29, `targetSdk` 36, `compileSdk` 37.1.
- **Legacy code:** `com.example`, deleted in `S-8`. Do not copy its patterns into the new package. Blueprint §8 lists what may be reused.

## 1. Working rules

**Documents**

- `docs/TARGET_BLUEPRINT.md` holds the design, the steps and every ID used here: `OD`, `A`, `R`, `M`, `B`, `INV`, `G`, `S`, `N`. Read the active step and the sections it refers to before coding.
- `docs/AUDIT_REPORT.md` holds the findings on the old app: `PROT`, `EDIT`, `XFER`, `VIEW`, `SEC`, `BUILD`.
- This file wins on gates, host and device rules. The blueprint wins on everything else. If they disagree, tell the owner and align the other one.

**Scope**

- Work on one step at a time. Do not start later steps or refactor unrelated files.
- Run every `git`, `./gradlew` and `./scripts/*` command from `~/project/miniclient-android`. Sessions may open elsewhere.
- Write only inside this repository. Exceptions: temporary files, Gradle's own caches and build output, and `~/.cache/miniclient/` through `scripts/fetch-upstream-miniserve.sh`.
- `~/project/miniserve` is read-only: no edits, formatting, `cargo` or `git` there. Its `target/debug/miniserve` is both the contract-test binary and the running dev server, so a rebuild would change both.
- Never edit `~/.bashrc`, `~/.gradle/`, the JDK or the Android SDK.

**Ask the owner first** before you:

- depart from the blueprint or this file, or reorder, merge or skip steps;
- change SDK levels, or add a permission, intent filter, plugin or dependency that the blueprint does not list;
- weaken an invariant (`INV-n`) or a gate, or move a check to another gate;
- run `git push`, amend, rebase, force-push or delete a branch.

**Commits**

- Commit on `reimplementation`, after the required gate passes.
- Use Angular style: `<type>(<scope>): <imperative lowercase summary>`, at most 72 characters, no trailing period. Wrap the body at 72 and cite the step and the IDs it covers.
- Types: `feat`, `fix`, `refactor`, `build`, `ci`, `test`, `docs`, `chore`, `perf`, `style`.
- Scopes: `core`, `protocol`, `storage`, `servers`, `files`, `editing`, `transfers`, `markdown`, `ui`, `browse`, `viewer`, `editor`, `settings`, `contract`. Omit the scope for repo-wide changes.
- Never commit `local.properties`, `.env`, `*.jks` or `*.keystore`.

## 2. Gates

| Gate | When |
| :--- | :--- |
| **Fast loop** | While iterating |
| **Commit gate** | Before every commit, except commits that change only documentation (`AGENTS.md`, `README.md`, `docs/`) |
| **Full gate** | Instead of the Commit gate at `S-1`, `S-8`, `S-14`, `S-23`, `S-26` and `S-27`, and for any commit that touches a trigger below |
| **Device gate** | At every step whose Verify line runs `check-device.sh` |
| **Clean check** | After committing `S-1`, `S-8`, `S-15`, `S-20`, `S-25` and `S-27` |

```bash
# Fast loop: one of these
./gradlew :app:compileDebugUnitTestKotlin
./gradlew :app:testDebugUnitTest --tests '<pattern>'

# Commit gate
./scripts/check.sh

# Full gate (replaces "check.sh && assembleRelease" in the blueprint's Verify lines)
./scripts/check.sh :app:compileDebugAndroidTestKotlin :app:assembleRelease

# Device gate
./scripts/check-device.sh <serial> [fully.qualified.TestClass]
```

**Full gate triggers:** Gradle files, the version catalog, the wrapper, dependencies, the manifest, ProGuard rules, `app/src/main/res/`, `app/src/main/assets/`, `tools/markdown/`, `app/src/androidTest/`, navigation routes, and serialization configuration.

**Clean check:** run this as one command, in the background or with a long timeout. It builds the committed state of the local repository, and `clean` frees the shared RAM disk.

```bash
(
  set -euo pipefail
  D=$(mktemp -d)
  trap 'cd "$D/r" && ./gradlew clean || true; rm -rf "$D"' EXIT
  git clone ~/project/miniclient-android "$D/r"
  cd "$D/r"
  ./scripts/check.sh :app:compileDebugAndroidTestKotlin :app:assembleRelease --no-build-cache
)
```

If it passes only with another flag or an extra `clean`, the step is not done. Report it.

**What exists when**

- **Before `S-1`:** there is no `./gradlew`. `S-1` generates it.
- **Before `S-2`:** there is no `check.sh`. In the commands above, use `./gradlew --continue :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` in its place.
- **From `S-2`:** the gates need both binaries in `MINISERVE_BINS`. Run `scripts/fetch-upstream-miniserve.sh` once to get the upstream one.
- **From `S-8`:** Kotlin and lint warnings are errors, and there is no lint baseline.
- **From `S-14`:** `check.sh` also checks the Markdown assets.

**Rules**

- Every gate compiles, so do not run a compile task right before one.
- Run one Gradle build at a time in this checkout, and let it finish. A gate takes several minutes.
- Do not get a gate to pass with `@Ignore`, suppressions, skipped contract tests, a disabled `ArchitectureTest` rule, `ignoreTestSources = true`, `checkReleaseBuilds = false`, or lint exceptions beyond Blueprint §7.2.
- `S-1` sets `kotlin.compiler.execution.strategy=daemon`. Never go back to `in-process`, which disables incremental compilation. If the daemon fails to connect, fix the cause.

## 3. Host

This is a shared 4-core `aarch64` Linux machine. Set these before running a gate:

```bash
export JAVA_HOME=/home/coder/.jdks/jbr-21.0.11
export ANDROID_HOME=/home/coder/Android/Sdk
export PATH="$HOME/.nvm/versions/node/v24.22.2/bin:$PATH"
export MINISERVE_BINS="$HOME/project/miniserve/target/debug/miniserve:$HOME/.cache/miniclient/miniserve-0.35.0"
```

- Build output goes to `/mnt/fastdisk/coder/`, not `app/build/`. Use the paths that Gradle prints.
- Never run `pkill java` or similar, because other sessions share the daemons. Stop a daemon only if the first `currentDir=` in `~/.gradle/daemon/<version>/daemon-<pid>.out.log` is this checkout.
- When measuring build time, make each edit unique and ignore `FROM-CACHE` results.
- A read-only dev server (the fork, with `--viewers`) runs at `http://127.0.0.1:58880`.

## 4. Emulators

| Serial | API | Use for |
| :--- | :--- | :--- |
| `127.0.0.1:5557` | 29 | `S-7`, `S-8`, `S-10`, `S-12`, `S-18`, `S-21`, `S-23`, `S-24` (kill recovery), `S-27` |
| `127.0.0.1:5556` | 30 | `S-13`, `S-14`, `S-15`, `S-25` |
| `atlas-1:5555` | 37 | `S-7`, `S-8`, `S-23`, `S-24` (reboot), `S-26`, `S-27` |

- Always pass a serial, and use only these three. `emulator-5554` and `emulator-5556` are duplicates of the first two, and `127.0.0.1:5555` is not approved.
- Run only one device test run per emulator at a time.
- Reboot only `atlas-1:5555`. The other two are containers and may not come back. Test kill recovery there with `am kill` and `cmd jobscheduler run -f me.azraftaohid.miniclient.debug <job id>`.
- After the 6-hour limit test in `S-23`, run `adb -s atlas-1:5555 shell device_config delete activity_manager data_sync_fgs_timeout_duration`.
- **Reaching the host:** device tests should use `MockWebServer` on the device.
  - For a server on this machine, run `adb -s <serial> reverse tcp:<port> tcp:<port>` and connect to `127.0.0.1:<port>`. The two containers have no other route.
  - `atlas-1` can also use `http://100.85.59.55:<port>`.
  - The name `orbit-3` does not resolve on any emulator.
  - Remove only the mappings you added.

## 5. Architecture

Blueprint §4.2 lists what each package may import, and `ArchitectureTest` enforces it from `S-2`. "Android" there includes `androidx.*`. In addition:

- `AppGraph` belongs to the `Application` and holds everything that outlives a screen, including saves and transfers.
- Each screen has one ViewModel with plain constructor arguments, never `SavedStateHandle`. Each folder is its own navigation entry.
- Routes carry only server IDs, `RemotePath`s and draft IDs.
- Screens and `editing` reach the server only through `RemoteFiles`. Only `transfers`, `ServerConnector` and the media data source that `AppGraph` builds use `protocol` directly.
- Do not add an interface with a single implementation. Test real classes against `MockWebServer`, real miniserve processes and temporary folders.
- Never swallow `CancellationException`. Make OkHttp calls through `CancellableCall`.
- No `Log`, `println` or `printStackTrace` in `app/src/main/`.

## 6. Rules that are easy to break

Blueprint §5 and §6 have the full list. A mistake here leaks a password or loses data:

- **Passwords** are stored only encrypted, in `noBackupFilesDir`. They never appear in server files, drafts, the transfer queue, routes, links or logs (`INV-1`). Backups contain only the server list and settings (`INV-9`).
- **Requests** carry the password only to the exact scheme, host and port of the server (`INV-2`). The first request to a new or changed address has none (`INV-5`). OkHttp's own redirects stay off, and HTTPS never becomes HTTP (`INV-3`).
- **Certificates** for saved servers validate against system CAs, Android's User CAs (when enabled), or user-imported custom CAs (stored in `noBackupFilesDir`) with full hostname verification, falling back to per-server TOFU approval (`INV-4`). External requests (`HttpClients.external`) use system CAs only. Never trust all certificates, and add no domain rules to the network security configuration.
- **Changes on the server** never follow redirects. They succeed only with a `303` that returns the random `Referer`, or after reading the result back (`B-2`, `INV-14`). Every upload sends `X-File-Hash` (`INV-15`).
- **Deletes** happen only in the cases listed in `INV-12`.
- **File content** is accepted only with a `Content-Disposition` header (`INV-19`), and size limits apply while reading (`INV-27`).
- **Editing** is allowed only for text that round-trips exactly (`INV-10`) and has loaded completely (`INV-11`). Unsaved text reaches the draft within one second (`INV-17`).
- **Markdown** runs only bundled scripts under the content policy in `S-14`, with no JavaScript interface. The app answers every request itself (`INV-7`).
- **Sorting is reversed for names:** name ascending sends `order=desc`, while size and date ascending send `order=asc` (`B-1`).
