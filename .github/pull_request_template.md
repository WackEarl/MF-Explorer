## What and why

<!-- The problem, and how this change solves it. Link the issue if there is one. -->

## How it was tested

<!-- New or changed tests, or manual checks. For a bug fix: the regression test fails without the fix. -->

## Checklist

- [ ] The change is described
- [ ] `./gradlew :app:testPipeDepth testDebugUnitTest assembleDebug lintVitalRelease` passes
- [ ] `./gradlew :app:detekt` passes
- [ ] Tests are added or updated, or it is explained why none are needed
- [ ] User-visible text is added to the default strings and is translatable where appropriate
- [ ] No passwords, private keys, private host names or personal paths in code, tests, logs or screenshots
