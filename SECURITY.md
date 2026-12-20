# Security policy

MF Explorer stores credentials for the file servers you add and connects to those servers over the network, so security reports are taken seriously.

## Reporting a vulnerability

Please **do not open a public issue** for a security problem.

Use GitHub's private vulnerability reporting instead: open the [Security tab](https://github.com/WackEarl/MF-Explorer/security) of the repository and choose **Report a vulnerability**. Only the maintainers can see the report.

Please include:

- the app version (shown in *About*) and the Android version of the device,
- what you did, what you expected and what happened,
- a minimal way to reproduce it, if you have one.

Remove passwords, private keys and private host names from anything you attach.

You will get an answer within a few days. A confirmed problem is fixed in a new release.

## Supported versions

Only the latest release receives security fixes. There are no backports to older releases.

## Notes on stored data

- Server passwords, SFTP private keys and their passphrases, WebDAV tokens and the password of the built-in FTP server are stored on the device, encrypted with a key that stays in the Android Keystore.
- The settings export file does not contain these credentials. It does contain server addresses, user names, paths and SFTP host keys. Export files made before version 2.4.0 can contain the credentials too, in plain text. Keep exported files private.
- See [PRIVACY.md](PRIVACY.md) for what the app stores and how.
