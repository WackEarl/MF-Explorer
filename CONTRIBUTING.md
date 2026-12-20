# Contributing to MF Explorer

Thank you for helping. Bug reports, ideas, documentation fixes and code are all welcome.

By taking part you agree to follow the [Code of Conduct](CODE_OF_CONDUCT.md). To report a security problem, **do not open an issue**; see [SECURITY.md](SECURITY.md).

MF Explorer is a modified fork of [Material Files](https://github.com/zhanghai/MaterialFiles) by Hai Zhang and is licensed under the GPL-3.0.

## Ask first for larger changes

For anything bigger than a small fix, please open an issue first and describe the problem and the idea, so the design can be agreed before code is written.

## Build and test

You need JDK 21 and the Android SDK (including the NDK version named in `app/build.gradle`).

```sh
git clone --recurse-submodules https://github.com/WackEarl/MF-Explorer.git
cd MF-Explorer
./gradlew :app:testPipeDepth testDebugUnitTest   # host and JVM unit tests
./gradlew assembleDebug lintVitalRelease         # debug APK and release lint
./gradlew :app:detekt                            # static analysis; new issues fail CI
```

The instrumented UI tests run on an emulator in CI.

## Pull requests

- Keep each pull request focused on one change.
- Add or update tests for new behaviour. A bug fix should come with a regression test that fails without the fix.
- Make sure the unit tests and lint pass.
- Describe what changed and how it was tested.
- Do not include passwords, private keys, private host names or personal paths in code, tests, logs or screenshots.

## Translations

Strings are in `app/src/main/res/values/strings.xml`; translations live in the `values-*` folders.

## Licence

By contributing, you agree that your contributions are licensed under the [GNU General Public License v3.0](LICENSE) or later.
