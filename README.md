# MiniClient

MiniClient is an Android app for the files on a [miniserve](https://github.com/svenstaro/miniserve) server. You can browse, view, edit, upload and download them. It also supports the [azraftaohid/miniserve](https://github.com/azraftaohid/miniserve) fork.

It needs Android 10 or later.

## Screenshots

<table>
  <tr>
    <td><img src="docs/screenshots/folder.png" width="200" alt="A folder on a server, shown as a list of files and folders"></td>
    <td><img src="docs/screenshots/markdown.png" width="200" alt="A Markdown document, rendered in the viewer"></td>
    <td><img src="docs/screenshots/editor.png" width="200" alt="A text file, open in the editor"></td>
    <td><img src="docs/screenshots/transfers.png" width="200" alt="The list of uploads and downloads"></td>
  </tr>
</table>

## Features

**Browse**

- Sort a folder by name, size or date, and filter it while typing.
- Create folders, and delete files and folders, where the server allows it.
- See the size of folders and the README below the list, if the server offers them.
- Copy or share the link to a file. It never contains your password.

**View**

| Type | What the app does |
| :--- | :--- |
| Text and code | Syntax colors, line numbers, word wrap, and find |
| Markdown | Rendered or as source, with tables, footnotes, task lists, math, images and links |
| Images and PDF | Zoom and pan |
| Audio and video | Plays with seeking. It pauses when you leave the screen |
| Anything else | Offers to download it or to open it in the browser |

**Edit**

- Create and edit text files, with undo, find and replace, a bar for symbols, and a preview for Markdown.
- Unsaved text is stored as a draft on the phone within a second. It is still there after the app was closed.
- Before saving, the app checks whether somebody else has changed the file. If so, it asks you.
- If the server does not overwrite files, the app can replace the file step by step after you confirm it. It uploads a temporary copy, deletes the old file, uploads the new one under the real name, and deletes the copy. If this is interrupted, the app offers to finish it.

**Transfer**

- Upload several files, photos or videos at once. The app asks first if a name already exists.
- Download files to `Downloads/MiniClient`, and folders as archives.
- Transfers continue in the background, three at a time, with a notification.
- A file download continues where it stopped, if the file is still the same.

**Several servers**

- Each server has its own address, user name, password and approved certificate.
- Deleting a server also deletes its password, drafts and transfers from the phone. Completed downloads stay.

## Installing

1. Download the APK from [Releases](https://github.com/azraftaohid/miniclient-android/releases).
2. Verify it, as described below.
3. Open it on the phone. Android asks whether the app that you open it with may install apps.

### Verify the download

**Checksum.** A SHA-256 checksum is published with each release. Compare it on a computer:

```bash
sha256sum -c <checksum file>          # Linux
shasum -a 256 -c <checksum file>      # macOS
```

```powershell
Get-FileHash <APK file> -Algorithm SHA256   # Windows. Compare the result yourself.
```

This only shows that the download is not damaged. Whoever can replace the APK on the page can also replace its checksum.

**Signing certificate.** The SHA-256 fingerprint of the signing certificate is published in the release notes. `apksigner` shows the one in the APK. It is part of the Android SDK's build-tools:

```bash
"$ANDROID_HOME"/build-tools/<version>/apksigner verify --print-certs <APK file>
```

Compare the line `certificate SHA-256 digest`. If it is the same as for your earlier versions, the APK comes from the same author. Keep the fingerprint from your first installation, because release notes can be changed.

Android itself refuses an update that is signed with another key.

## Supported servers

| | [azraftaohid/miniserve](https://github.com/azraftaohid/miniserve) `0.35.0-azraftaohid.5` | [svenstaro/miniserve](https://github.com/svenstaro/miniserve) `v0.35.0` |
| :--- | :--- | :--- |
| All features of the app | Yes | Yes |
| Web pages for text, Markdown and PDF (`--viewers`, `--render-*`) | Available. The app ignores them and shows the files itself | Not available |
| `--exclude`, `--include`, `--ignore-file` | Available | Not available |
| Continuing a download after the file has changed | The server sends the new file from its start | The server sends the rest of the new file. The app notices it and starts again |
| `--directory-size` with `--route-prefix` | A top-level folder with the same name as the prefix shows the size of the whole server | Works |

Other versions, including older ones, are untested.

### Recommended command

```bash
miniserve ~/share --tls-cert cert.pem --tls-key key.pem --auth 'alice:choose-a-password' -u -U -R -o overwrite
```

- **Put the folder first.** `-u` and `-R` can be followed by a folder, so they would take the next word as theirs.
- **`-R` allows deleting files and whole folders.** Leave it out if you do not need that. With `-o overwrite`, the app can save files without it.
- **`-o overwrite` applies to every client.** This app asks before an upload replaces a file. Others may not.
- **`--auth` is visible** in the shell history and to other users of the computer. `--auth-file <file>` avoids that. The file has one `user:password` per line.

If you have no certificate, make one, and print the fingerprint that the app will ask you to compare:

```bash
openssl req -x509 -newkey rsa:2048 -nodes -days 825 -subj "/CN=miniserve" -keyout key.pem -out cert.pem
openssl x509 -in cert.pem -noout -fingerprint -sha256
```

### Launch options

| Option | In the app |
| :--- | :--- |
| `-u` | Uploading, and creating and editing files. Like `-R`, it can be limited to some folders. |
| `-U` | Creating folders. Needs `-u`. |
| `-R` | Deleting files and folders. |
| `-o error` (the default) | The server refuses to overwrite. A saved file is replaced step by step if `-R` allows it. Otherwise the app offers Save As. An upload whose name exists can only be stored under another name. |
| `-o overwrite` | Files are replaced directly. The app asks first, except when you save a file that nobody else has changed since you opened it. |
| `-o rename` | The server keeps the old file and stores yours under another name. The app tells you. After saving an edited file, you can keep both. If `-R` allows it, you can also replace the original or delete the copy. |
| `--auth`, `--auth-file` | The app asks for the user name and password. |
| `--tls-cert`, `--tls-key` | HTTPS. See [Security](#security). |
| `--route-prefix` | Works. Add the prefix to the address. |
| `--random-route` | Works, but the address changes each time the server starts. Then you have to edit the saved server. |
| `-r`, `-g`, `-z` | Downloading folders as `.tar`, `.tar.gz` or `.zip`. |
| `--directory-size` | Folder sizes. |
| `--readme` | The README below the list of files. |
| `-l` | The app recognizes symlinks and warns before it deletes one. This matters because miniserve deletes what the link points to, even outside the shared folder. Without `-l`, there is no warning. |
| `-m`, `-M` | The file picker offers only the accepted types, or all files if Android does not know one of the types. |
| `-H` | Without it, the server hides names that start with a dot and refuses to create them. |
| `-I` | Folders cannot be browsed. |
| `-S`, `-O`, `-D` | The app uses its own sort order. With `-D`, folders always come first. |
| `-C` | Works. Files are transferred without compression. |
| `--index`, `--spa`, `--pretty-urls` | A folder that shows a web page can be opened in the browser, or its page downloaded. |
| `--file-external-url` | Works. Copied and shared links use the external address. |
| A single file instead of a folder | The app offers a preview and a download. |
| `--pastebin`, `--enable-webdav` | Not used by the app. |

### Not supported

- Login pages, single sign-on and client certificates in front of a server
- WebDAV and miniserve's pastebin form
- Uploading from another app's Share menu
- Keeping files offline
- Renaming or moving files, which miniserve does not offer
- Searching in subfolders

## Security

**Certificates**

- A certificate that Android trusts is accepted without a question.
- For any other certificate, such as a self-signed one, the app shows its SHA-256 fingerprint and asks. Compare it with the one on the server before you approve it.
- The approval is for this one certificate on this one server. If the server later has another one that Android does not trust, the app stops and asks again. This also happens after a renewal.
- There is no option to trust all certificates.

**Passwords**

- A password is sent only to the exact scheme, host and port of its server. The first request to a new or changed address contains none.
- Passwords are encrypted with a key in the Android Keystore, and are not part of backups. On a new phone, you have to enter them again.

**Backups.** Android's backups of this app contain only the settings and the list of servers. The list includes addresses, user names and approved certificates.

**HTTPS and HTTP**

- The app never follows a redirect from HTTPS to HTTP.
- If you add an `http://` address on the public internet, or change a server to one, the app warns you once.
- If you type an address without `http://` or `https://`, the app tries HTTPS first. It uses HTTP only if the server presents no certificate.

**Markdown**

- Documents are rendered with scripts that are part of the app. A content policy blocks all other scripts, and the page has no network access of its own.
- Images from other sites are loaded only after you tap "Load external images". The request does not contain your password.

**What this does not protect against**

- Without HTTPS, others on the same network can read and change everything, including your password. This is also true at home, and the app does not warn about private addresses.
- Somebody who can block HTTPS on your network can make the app fall back to HTTP if you add an address without a scheme. The saved address then starts with `http://`. Type `https://` to prevent this.
- The app encrypts passwords only. Drafts are in its private storage, and downloads are ordinary files in your Downloads folder.

## Limits

### Transfers in the background

If Android closes the app or the phone restarts, unfinished transfers continue like this:

| Transfer | What happens |
| :--- | :--- |
| Download of a single file | Continues by itself where it stopped. Starts from zero if the file has changed. |
| Upload of up to 25 MiB | Starts again by itself. |
| Larger upload, or a folder as an archive | Waits until you tap the notification or open the app. Then it starts again. |

- For this, the app asks Android to run it every 15 minutes. Android decides when it really does.
- An upload can continue only if the app that the file comes from still allows reading it. Otherwise, choose the file again.
- On Android 15 and later, transfers may run in the background for six hours a day. Then they pause. Opening the app continues all of them. Until then, the table applies.

### Sizes

| | Limit |
| :--- | :--- |
| View text | 4 MiB, with syntax colors up to 150,000 characters |
| Edit text | 1 MiB |
| Render Markdown | 1 MiB. Larger documents are shown as source |
| Images | 50 MiB |
| PDF | The app asks before it loads more than 100 MiB |

### Other limits

- **Text encodings:** only UTF-8 can be edited. Other text can be viewed, but some characters may look wrong. Files that contain zero bytes, such as most UTF-16 text, are not shown as text.
- **Archives:** the app reports a `.zip` or `.tar.gz` that the server could not finish. A broken `.tar` looks complete, so check it yourself.
- **Simultaneous changes:** if somebody else creates a file with the same name just before or during your upload, the server can replace it without a question, and the app cannot prevent that.
- **Permissions:** miniserve gives every uploaded file the same permissions. Saving a script therefore removes its executable bit, unless the server's `--chmod` option sets it. The file's owner can change too.

## Building and testing

### Requirements

- JDK 21
- Android SDK with `platforms;android-37.1`, and `ANDROID_HOME` set to its folder
- Node.js 24 with npm, for `check.sh`
- Linux on x86_64 or arm64, for the tests against real servers
- Docker, or another way to get the fork's binary

### From a clean checkout

```bash
git clone https://github.com/azraftaohid/miniclient-android.git
cd miniclient-android

# Upstream miniserve. The script checks its SHA-256.
scripts/fetch-upstream-miniserve.sh

# The fork, copied out of its container image
container=$(docker create ghcr.io/azraftaohid/miniserve:v0.35.0-azraftaohid.5)
docker cp "$container:/app/miniserve" "$HOME/.cache/miniclient/miniserve-fork"
docker rm "$container"
export MINISERVE_BINS="$HOME/.cache/miniclient/miniserve-fork:$HOME/.cache/miniclient/miniserve-0.35.0"

./scripts/check.sh
./scripts/check-device.sh <serial> [fully.qualified.TestClass]
./gradlew :app:assembleRelease
```

- **`check.sh`** compares the bundled Markdown scripts with their sources, builds the debug app, and runs the JVM tests and Android Lint. The JVM tests include tests against both servers. GitHub Actions runs the same script on every push.
- **`check-device.sh`** runs the device tests. `adb devices` lists the serials. Use an emulator, because the tests delete the servers and transfers of the debug app. The debug build is called "MiniClient [Dev]" and has its own application ID, so a released app on the same device is not touched.

### Signing a release

Without `KEYSTORE_PATH`, or if there is no file at that path, the release APK is **unsigned**. Android does not install it.

| Variable | Meaning |
| :--- | :--- |
| `KEYSTORE_PATH` | Absolute path of the keystore |
| `STORE_PASSWORD` | Password of the keystore |
| `KEY_ALIAS` | Name of the key. The default is `upload` |
| `KEY_PASSWORD` | Password of the key |

Read the passwords from a prompt, so that they do not end up in the shell history. In Bash:

```bash
export KEYSTORE_PATH=/absolute/path/to/release.jks
read -rsp 'Keystore password: ' STORE_PASSWORD; echo
read -rsp 'Key password: ' KEY_PASSWORD; echo
export STORE_PASSWORD KEY_PASSWORD
./gradlew :app:assembleRelease --no-configuration-cache
unset STORE_PASSWORD KEY_PASSWORD
```

`--no-configuration-cache` keeps Gradle from storing the passwords in its configuration cache.

The key stays on the owner's machine, and never goes into git or CI. Keep backups of it in two places. Without the key, no update can be installed over an existing copy of the app.

## Architecture

The app is one Gradle module, written in Kotlin with Jetpack Compose. Each screen has its own ViewModel. Saves and transfers belong to the application, so they continue when a screen closes.

| Package | Contents |
| :--- | :--- |
| `core` | Plain Kotlin types: paths, addresses, text, file types, limits, errors |
| `protocol` | miniserve over HTTP: requests, HTML parsing, certificates |
| `storage` | Small stores on the phone, encryption, the Downloads folder |
| `servers` | Saved servers, passwords, connecting |
| `files` | How screens read and change what is on a server |
| `editing` | Drafts and saving |
| `transfers` | Queue, uploads, downloads, background service, recovery |
| `ui` | Screens and navigation |

`ArchitectureTest` checks which packages may use each other. The design and its reasons are in [docs/TARGET_BLUEPRINT.md](docs/TARGET_BLUEPRINT.md), and the working rules in [AGENTS.md](AGENTS.md).

## License

MiniClient is available under the [MIT License](LICENSE).

The app lists its open source components and their licenses under Settings > About > Open source licenses.
