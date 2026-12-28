# MiniClient

MiniClient is an Android app for browsing and managing files on a [miniserve](https://github.com/svenstaro/miniserve) server.

<table>
  <tr>
    <td><img src="docs/screenshots/folder.png" width="200" alt="A folder on a server, shown as a list of files and folders"></td>
    <td><img src="docs/screenshots/markdown.png" width="200" alt="A Markdown document, rendered in the viewer"></td>
    <td><img src="docs/screenshots/editor.png" width="200" alt="A text file, open in the editor"></td>
    <td><img src="docs/screenshots/transfers.png" width="200" alt="The list of uploads and downloads"></td>
  </tr>
</table>

## Features

- **Browse:** sort and filter folders, create folders, delete files, and share links.
- **View:** open text, code, Markdown, images, PDFs, audio and video in the app.
- **Edit:** create and edit text files, with find and replace, Markdown preview and automatic drafts.
- **Transfer:** upload several files at once, and download files or whole folders in the background.
- **Connect:** save several servers. Passwords are encrypted on your phone, and self-signed certificates work once you approve their fingerprint.

## Install

Requires Android 10 or later.

1. On your phone, download the `.apk` file from the [latest release](https://github.com/azraftaohid/miniclient-android/releases/latest).
2. Open it, and allow installing from this source if Android asks.

Each release also includes a `.sha256` file for checking the download.

## Connect to a server

If you don't have a server yet, [install miniserve](https://github.com/svenstaro/miniserve#how-to-install) and share a folder:

```bash
miniserve ~/share --auth 'alice:choose-a-password' -u -U -R -o overwrite
```

Then add the server's address in the app, such as `http://192.168.1.10:8080`.

The options decide what the app can do:

| Option | Allows |
| :--- | :--- |
| `-u` | Uploading and editing files |
| `-U` | Creating folders (needs `-u`) |
| `-R` | Deleting files and folders |
| `-o overwrite` | Replacing existing files |
| `-r`, `-g`, `-z` | Downloading folders as `.tar`, `.tar.gz` or `.zip` |

Without HTTPS, others on the network can read your files and password. Add `--tls-cert` and `--tls-key` to turn it on.

MiniClient is tested with miniserve `v0.35.0` and the [azraftaohid/miniserve](https://github.com/azraftaohid/miniserve) fork `0.35.0-azraftaohid.5`. Other versions may work.

## Limitations

- Only UTF-8 text files up to 1 MiB can be edited.
- Files can't be renamed or moved, because miniserve doesn't support it.
- If Android closes the app or the phone restarts, uploads over 25 MiB and folder downloads wait until you open the app, then start again.
- On Android 15 and later, transfers pause after six hours in the background. Open the app to continue them.

## Development

You need JDK 21 and the Android SDK with platform 37.1. Set `ANDROID_HOME` to the SDK folder, and connect a device or start an emulator.

```bash
git clone https://github.com/azraftaohid/miniclient-android.git
cd miniclient-android
./scripts/install-debug.sh
```

This builds, installs and opens the debug app, which can be installed alongside the release version.

`./scripts/check.sh` runs the tests and lint. It also needs Node.js 24 and two miniserve binaries; the [CI workflow](.github/workflows/check.yml) shows how to get them.

## License

[MIT](LICENSE)
