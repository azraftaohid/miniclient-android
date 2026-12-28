# Release Build Protocol

This document describes the manual protocol for producing signed MiniClient release artifacts (`.apk` and `.apk.sha256`) ready to upload to GitHub Releases.

Tests, Android Lint, and device checks are intentionally **not** part of this protocol. Run the required quality gates from [`AGENTS.md`](../AGENTS.md) before starting a release build.

## 1. Prerequisites

Before producing a release build:

1. **Checks already passed:** all required unit, lint, and device checks for the release commit have already been run and passed.
2. **Version bumped and committed:** `versionCode` (monotonically increasing integer) and `versionName` (semantic version without a leading `v`, e.g. `0.2.1`) are updated in [`app/build.gradle.kts`](../app/build.gradle.kts) and committed, e.g.:
   ```bash
   chore(release): bump version name to v0.2.1
   ```
3. **Clean working tree:** `git status` shows no uncommitted changes on the release commit.
4. **Local toolchain:** JDK 21 (`JAVA_HOME`) and Android SDK (`ANDROID_HOME`) are installed. On the dev host (see [`AGENTS.md`](../AGENTS.md#3-host)):
   ```bash
   export JAVA_HOME=/home/coder/.jdks/jbr-21.0.11
   export ANDROID_HOME=/home/coder/Android/Sdk
   ```
5. **Signing keystore available locally:** `miniclient-release.jks` is present in the repository root (or passed via `KEYSTORE_PATH` / `--keystore`). Per Blueprint `A-8`, releases are signed only on the owner's machine; CI never holds the signing key, and `*.jks` / `*.keystore` are gitignored and must never be committed.

## 2. Build & Package Artifacts

### Option A: VS Code task (recommended)

1. Open the Command Palette (`Ctrl+Shift+P` / `Cmd+Shift+P`) → **Tasks: Run Task** (or **Tasks: Run Build Task**).
2. Select **`Android: Build GitHub Release (APK & Checksum)`**.
3. Enter the keystore password (and key password, or press Enter to reuse the keystore password) when prompted in the terminal.

### Option B: Command line

From `~/project/miniclient-android`:

```bash
./scripts/build-release.sh
```

Useful flags:

| Flag | Purpose |
| :--- | :--- |
| `--clean` | Run `:app:clean` before `:app:assembleRelease` for a fresh release build |
| `--skip-build` | Package and verify an already-built signed `app-release.apk` (no password prompt) |
| `--allow-dirty` | Bypass the confirmation prompt if the git working tree has uncommitted changes |
| `-k, --keystore PATH` | Use a keystore at a custom path (defaults to `$KEYSTORE_PATH` or `miniclient-release.jks`) |
| `-a, --alias ALIAS` | Specify the key alias inside the keystore (defaults to `$KEY_ALIAS` or `key0`, auto-detecting a single private key if absent) |
| `-o, --output-dir DIR` | Write the two output files to a custom directory |

## 3. What the Protocol Does

[`scripts/build-release.sh`](../scripts/build-release.sh) runs these steps in order:

1. **Preflight check:** reports the current branch and commit SHA, and prompts for confirmation if the git working tree has uncommitted changes.
2. **Interactive credential verification:** prompts for the keystore and key passwords on the TTY, validates the keystore password and key alias via `keytool -list -storepass:env`, and keeps passwords only in unexported shell variables that are cleared on exit.
3. **Signed minified build (no tests):** runs `:app:assembleRelease` with `--no-daemon --no-configuration-cache` and signing environment variables scoped strictly to that Gradle process, so passwords are never retained in a Gradle daemon or on-disk configuration cache. Resolves `buildDir` dynamically via `:app:properties` (handling the RAM disk build directory transparently).
4. **Artifact verification:**
   - Reads `output-metadata.json` and confirms `applicationId` is `me.azraftaohid.miniclient`, `variantName` is `release`, and the APK is signed.
   - Verifies the APK signature with `apksigner verify --print-certs` and prints the signer DN and certificate SHA-256 digest.
   - Confirms with `aapt2 dump badging` (when available) that the embedded package name, `versionCode`, and `versionName` match and `android:debuggable` is not set.
5. **Staging & checksum generation:** copies the signed APK into `build/release/v<versionName>/` (gitignored via `/build`), generates the `.sha256` file using the basename only, and self-verifies it with `sha256sum -c` (or `shasum -a 256 -c`).

## 4. Output Files

Each run writes exactly two GitHub-ready files into `build/release/v<versionName>/`:

```text
build/release/v<versionName>/
├── miniclient-android-v<versionName>-c<versionCode>.apk
└── miniclient-android-v<versionName>-c<versionCode>.apk.sha256
```

Example for `versionName = "0.2.1"` and `versionCode = 3`:

- `build/release/v0.2.1/miniclient-android-v0.2.1-c3.apk`
- `build/release/v0.2.1/miniclient-android-v0.2.1-c3.apk.sha256`

The `.sha256` file uses standard `sha256sum` format with the filename only (no directory prefix), so users can verify downloads directly:

```bash
sha256sum -c miniclient-android-v0.2.1-c3.apk.sha256      # Linux
shasum -a 256 -c miniclient-android-v0.2.1-c3.apk.sha256  # macOS
```

## 5. Uploading to GitHub Releases

After confirming the printed version, commit SHA, and signing certificate SHA-256 fingerprint match earlier releases:

1. **Tag and push** the release commit (owner action):
   ```bash
   git tag v<versionName>
   git push origin main v<versionName>
   ```
2. **Create the GitHub release** and attach both files from `build/release/v<versionName>/`—either via the GitHub web UI or with the GitHub CLI (creating a draft first so you can review notes before publishing):
   ```bash
   gh release create v<versionName> \
     build/release/v<versionName>/miniclient-android-v<versionName>-c<versionCode>.apk \
     build/release/v<versionName>/miniclient-android-v<versionName>-c<versionCode>.apk.sha256 \
     --title "v<versionName>" --generate-notes --draft
   ```
3. Review the draft release notes (including the signing certificate SHA-256 fingerprint if desired) and publish.
