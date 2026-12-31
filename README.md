<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="art/readme/banner-dark.svg">
    <img src="art/readme/banner-light.svg" alt="MF Explorer" width="720">
  </picture>
</p>

<h3 align="center">Your network media, everywhere</h3>

<p align="center">
  An open source Android file manager for local files and network shares over SFTP, SMB, FTP, FTPS, WebDAV and NFSv3,<br>
  with built-in viewers for images, videos and PDFs and a built-in audio player.
</p>

<p align="center">
  <a href="#screenshots">Screenshots</a> ·
  <a href="#features">Features</a> ·
  <a href="#install">Install</a> ·
  <a href="#faq">FAQ</a> ·
  <a href="#development">Development</a> ·
  <a href="#contributing">Contributing</a> ·
  <a href="#license">License</a>
</p>

<p align="center">
  <a href="https://github.com/WackEarl/MF-Explorer/actions/workflows/android.yml"><img src="https://github.com/WackEarl/MF-Explorer/actions/workflows/android.yml/badge.svg?branch=master" alt="Android CI status"></a>
  <a href="https://github.com/WackEarl/MF-Explorer/actions/workflows/android-emulator.yml"><img src="https://github.com/WackEarl/MF-Explorer/actions/workflows/android-emulator.yml/badge.svg?branch=master" alt="Emulator test status"></a>
  <a href="https://github.com/WackEarl/MF-Explorer/releases"><img src="https://img.shields.io/github/v/release/WackEarl/MF-Explorer?include_prereleases" alt="Latest release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/WackEarl/MF-Explorer" alt="License: GPL-3.0"></a>
  <img src="https://img.shields.io/badge/Android-12%2B%20(API%2031)-3DDC84?logo=android&logoColor=white" alt="Android 12 or newer">
</p>

## Why MF Explorer?

MF Explorer is a modified fork of [Material Files](https://github.com/zhanghai/MaterialFiles) by [Hai Zhang](https://github.com/zhanghai). It keeps the Material Design file manager at its core and focuses on working with files on servers and network storage.

## Screenshots

<table>
<tr>
<td width="25%" align="center"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" alt="Folder tabs"><br>Folder tabs</td>
<td width="25%" align="center"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" alt="Photo grid"><br>Photo grid</td>
<td width="25%" align="center"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" alt="Image viewer"><br>Image viewer</td>
<td width="25%" align="center"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" alt="Audio player"><br>Audio player</td>
</tr>
<tr>
<td width="25%" align="center"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" alt="Video player"><br>Video player</td>
<td width="25%" align="center"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/6.png" alt="PDF viewer"><br>PDF viewer</td>
<td width="25%" align="center"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/7.png" alt="Add a storage"><br>Add a storage</td>
<td width="25%" align="center"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/8.png" alt="Dark mode"><br>Dark mode</td>
</tr>
</table>

## Features

<table>
<tr>
<td width="50%" valign="top">

**🌐 Network storage**
- SFTP, with password or private key
- SMB, with discovery of SMB servers on the local network
- FTP and FTPS, with implicit or explicit TLS
- WebDAV, with password or access token
- NFSv3, with pipelined reads
- Timeouts for FTP and SFTP, so a silent server does not block the others
- Cached connections are dropped when the network or a storage changes
- Stored credentials are encrypted with the Android Keystore

</td>
<td width="50%" valign="top">

**🎬 Viewers**
- Video player (AndroidX Media3) for local and network files, with A-B repeat, repeat of the whole video, speed from 0.25× to 2×, pinch zoom with pan, double tap to seek, swipes for position, brightness and volume, and a remembered position for files of five minutes or more
- Audio player (AndroidX Media3) for local and network files, with a queue from the file list, shuffle, repeat of all or one, speed from 0.25× to 2×, the cover from the tags or from the folder, playback in the background with notification and lock screen controls, and a remembered position for files of five minutes or more
- PDF viewer (AndroidX PDF) for local and network files, with a page indicator, go to page and a remembered reading position; with SDK extension 13 also text search, text selection and password prompts, otherwise page rendering with "Open with" as a fallback
- Image viewer tuned for network shares:
  - Huge photos and panoramas load in tiles and zoom to full resolution
  - Instant preview from the thumbnail or the JPEG's embedded EXIF preview
  - The visible image loads first; images you swipe past stop loading
  - Interrupted large images resume instead of starting over
  - A slow share shows an error page with retry, not an endless spinner
- Text editor with a choice of encoding
- "Open with" still offers other apps

</td>
</tr>
<tr>
<td valign="top">

**🗂️ File operations**
- Trash: deleted files move to a trash folder on the same storage, can be restored, and the trash can be emptied automatically after a number of days
- Batch rename of selected files, with a pattern (`{name}`, `{ext}`, `{n}`, `{n:3}`, `{date}`) or search and replace with optional regular expressions, and a preview
- View and extract common archives, and create ZIP (optionally with a password), 7z and TAR.XZ archives
- Running file jobs in the toolbar
- Symbolic links, file permissions and SELinux context
- Root access

</td>
<td valign="top">

**⚙️ App**
- Folder tabs that survive a restart (can be turned off)
- Breadcrumb navigation
- List and grid view, with an optional image, video or album cover preview on folders
- Built-in FTP server to share files from the device
- Export and import of settings, servers, tabs and folder view
- Opt-in debug log for image loading and video playback (first frame, buffering, decoders, errors, seeks), without paths, hosts or file names, shareable from the settings
- Custom colors, and a night mode with optional true black
- TalkBack labels for the add buttons, the selection state in the file list and the video controls

</td>
</tr>
</table>

> [!NOTE]
> The settings export file contains no credentials: server passwords, SFTP private keys and their passphrases, WebDAV access tokens and the FTP server password are left out. It does contain the server addresses, ports, user names and paths, and the known SFTP host keys. After an import on another device, enter the credentials again in each server's edit screen; on the same device the existing credentials are kept. The import leaves the built-in FTP server settings and the SFTP host keys of the device as they are.

## Install

MF Explorer needs **Android 12 (API 31)** or newer.

The application id is `com.wackearl.mfexplorer` and the APK is signed with its own key, so it installs as a separate app next to Material Files.

### Install via F-Droid repo

You can install MF Explorer and receive updates through the [WackEarl F-Droid repository](https://wackearl.github.io/fdroid/) using [F-Droid](https://f-droid.org/), [Neo Store](https://github.com/NeoApplications/Neo-Store), or [Droid-ify](https://github.com/Droid-ify/client):

<p>
  <img src="art/readme/fdroid-qr.png" alt="WackEarl F-Droid repository QR code" width="180">
</p>

- **Repository URL:** `https://wackearl.github.io/fdroid/repo`
- **Fingerprint (SHA-256):** `57C8 423A 7E74 6B05 D7CC 904E 7556 2EE2 694E 589F 7BB8 DD32 83FA 6EE0 F5AA D548`

### Direct APK download

Download the signed APK (`MF-Explorer-<version>.apk`) from the [releases page](https://github.com/WackEarl/MF-Explorer/releases) and install it.

## FAQ

**Where are my server passwords stored?**
On the device only, encrypted with a key that stays in the Android Keystore. The settings export leaves them out, see [SECURITY.md](SECURITY.md).

**Does the app send data anywhere?**
No. It has no analytics or crash reporting and no telemetry, and it connects only to servers you add. See [PRIVACY.md](PRIVACY.md).

**Why a separate app next to Material Files?**
MF Explorer has its own application id, `com.wackearl.mfexplorer`, and its own signing key, so both apps can be installed side by side.

**How do I report a security problem?**
Privately, with GitHub's private vulnerability reporting on the Security tab, not in a public issue. See [SECURITY.md](SECURITY.md).

**Does the built-in FTP server start by itself?**
No. It runs only after you start it. Without a password it starts only with anonymous login turned on.

**Which Android version do I need?**
Android 12 (API 31) or newer.

## Development

Requirements: JDK 21, the Android SDK and the Android NDK (the NFS client is built from the `libnfs` submodule).

```sh
git clone --recurse-submodules https://github.com/WackEarl/MF-Explorer.git
cd MF-Explorer
./gradlew assembleDebug
```

If you cloned without submodules, run `git submodule update --init` first.

Checks that CI runs on every push and pull request:

```sh
./gradlew :app:testPipeDepth
./gradlew :app:detekt
./gradlew testDebugUnitTest :app:jacocoTestReport
./gradlew assembleDebug lintDebug lintVitalRelease
```

Instrumented tests run on an Android emulator in CI. For a signed release build, copy [`signing.properties.example`](signing.properties.example) to `signing.properties` and fill in your keystore.

The `namespace` and the Java/Kotlin packages are still `me.zhanghai.android.files`.

## Contributing

Bug reports and pull requests are welcome in the [issue tracker](https://github.com/WackEarl/MF-Explorer/issues). Please make sure the CI checks above pass locally, and add tests for fixes and new features.

Security issues: see [SECURITY.md](SECURITY.md). Privacy: see [PRIVACY.md](PRIVACY.md).

## Credits

MF Explorer is based on [Material Files](https://github.com/zhanghai/MaterialFiles), an open source Material Design file manager created by [Hai Zhang](https://github.com/zhanghai) ([website](https://resume.zhanghai.me/)). This project keeps the original copyright notices and adds its own changes on top. Modifications in this repository are dated 2026.

## License

MF Explorer is licensed under the [GNU General Public License v3.0](LICENSE).

    Copyright (C) 2018 Hai Zhang

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>.
