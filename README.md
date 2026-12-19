<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="art/readme/banner-dark.svg">
    <img src="art/readme/banner-light.svg" alt="MF Explorer" width="720">
  </picture>
</p>

<h3 align="center">Your network media, everywhere</h3>

<p align="center">
  An open source Android file manager for local files and network shares over SFTP, SMB, FTP, FTPS, WebDAV and NFSv3,<br>
  with built-in viewers for images, videos and PDFs.
</p>

<p align="center">
  <a href="#features">Features</a> ·
  <a href="#install">Install</a> ·
  <a href="#build">Build</a> ·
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

MF Explorer is a modified fork of [Material Files](https://github.com/zhanghai/MaterialFiles) by [Hai Zhang](https://github.com/zhanghai). It keeps the Material Design file manager at its core and focuses on working with files on servers and network storage.

## Features

<table>
<tr>
<td width="50%" valign="top">

**🌐 Network storage**
- SFTP, with password or private key
- SMB, with discovery of SMB servers on the local network
- FTP and FTPS
- WebDAV
- NFSv3, with pipelined reads
- Timeouts for FTP and SFTP, so a silent server does not block the others
- Cached connections are dropped when the network or a storage changes
- Stored credentials are encrypted with the Android Keystore

</td>
<td width="50%" valign="top">

**🎬 Viewers**
- Video player (AndroidX Media3) for local and network files, with A-B repeat, repeat of the whole video, slow motion down to 0.25× and pinch zoom with pan
- PDF viewer (AndroidX PDF) for local and network files; with SDK extension 13 also text search, text selection and password prompts, otherwise page rendering with "Open with" as a fallback
- Image viewer built for photos on network shares:
  - Swipe through the images of a folder in the order of the file list, with the position shown in the toolbar
  - Animated GIFs (on Android 9+ also animated WebP via the system decoder) and SVG
  - Large photos and panoramas are shown in tiles: zoom in to full resolution without running out of memory; EXIF rotation and mirroring are respected
  - A thumbnail appears instantly while the full image loads, for large JPEGs straight from their EXIF preview
  - The image you look at loads first; only its direct neighbours preload, and images you swiped past stop loading
  - Images already read from a share are not read again when you go back, and an interrupted large image resumes where it stopped
  - A slow or unreachable share shows a readable error page instead of an endless spinner; tap it to retry
  - Full-screen mode, share, and delete to the trash or permanently
  - Images opened from inside the app go straight to the built-in viewer, and other apps can open images in it too
- Text editor
- "Open with" still offers other apps

</td>
</tr>
<tr>
<td valign="top">

**🗂️ File operations**
- Trash: deleted files move to a trash folder on the same storage, can be restored, and the trash can be emptied automatically after a number of days
- Batch rename of selected files, with a pattern (`{name}`, `{ext}`, `{n}`, `{n:3}`, `{date}`) or search and replace with optional regular expressions, and a preview
- View, extract and create common archives
- Running file jobs in the toolbar
- Symbolic links, file permissions and SELinux context
- Root access

</td>
<td valign="top">

**⚙️ App**
- Folder tabs that survive a restart (can be turned off)
- Breadcrumb navigation
- Built-in FTP server to share files from the device
- Export and import of settings, servers, tabs and folder view
- Opt-in debug log for image loading and video playback (first frame, buffering, decoders, errors, seeks), without paths, hosts or file names, shareable from the settings
- Custom colors, and a night mode with optional true black

</td>
</tr>
</table>

> [!NOTE]
> The settings export file contains no credentials: server passwords, SFTP private keys and their passphrases, WebDAV access tokens and the FTP server password are left out. It does contain the server addresses, ports, user names and paths, and the known SFTP host keys. After an import on another device, enter the credentials again in each server's edit screen; on the same device the existing credentials are kept.

## Install

MF Explorer needs **Android 12 (API 31)** or newer.

Download the signed APK (`MF-Explorer-<version>.apk`) from the [releases page](https://github.com/WackEarl/MF-Explorer/releases) and install it. The application id is `com.wackearl.mfexplorer` and the APK is signed with its own key, so it installs as a separate app next to Material Files.

## Build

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
