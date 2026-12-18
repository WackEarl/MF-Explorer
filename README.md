# MF Explorer

A modified fork of [Material Files](https://github.com/zhanghai/MaterialFiles) by [Hai Zhang](https://github.com/zhanghai). The application id is `com.wackearl.mfexplorer`, and this fork is signed with its own key, so it installs as a separate app next to Material Files. The `namespace` and the Java/Kotlin packages are still `me.zhanghai.android.files`.

## Based on Material Files by Hai Zhang

MF Explorer is a modified fork of [Material Files](https://github.com/zhanghai/MaterialFiles), an open source Material Design file manager created by [Hai Zhang](https://github.com/zhanghai).

- Upstream repository: https://github.com/zhanghai/MaterialFiles
- License: [GNU General Public License v3.0](LICENSE)
- Author: [Hai Zhang](https://github.com/zhanghai) ([website](https://resume.zhanghai.me/))

This project keeps the original copyright notices and adds its own changes on top. Modifications in this repository are dated 2026.

## Requirements

Android 12 (API 31) or newer.

## Added in this fork

- NFSv3, with pipelined reads
- Folder tabs that survive a restart (can be turned off in the settings)
- Running file jobs in the toolbar
- Video player (AndroidX Media3) for local and network files, with A-B repeat, repeat of the whole video, slow motion down to 0.25× and pinch zoom with pan. "Open with" still offers other video apps.
- PDF viewer (AndroidX PDF) for local and network files. With SDK extension 13 it also offers text search (the magnifier in the toolbar), text selection and password prompts. Devices without that extension, which not every Android 12 device has, only render the pages; there the toolbar menu has "Open with" to hand an encrypted or otherwise unsupported document to another app.
- Export and import of settings, servers, tabs and folder view. The file stores passwords, SFTP private keys and WebDAV tokens in plain text.

## Also included

- Breadcrumb navigation
- Root access
- View, extract and create common archives
- FTP, FTPS, SFTP, SMB and WebDAV
- Custom colors, and a night mode with optional true black
- Symbolic links, file permissions and SELinux context

## License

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
