# ADR 0001: Dependencies by constructor, not by global singleton

Status: accepted (22 December 2026)

## Context

The code base has many top-level `object`s (about a hundred) and the `Settings.*` singletons. A class that reaches for one of them cannot be tested without it: a test that needs a different clock, cipher or store has to change a global, and a global that is changed has to be put back. `SecretCiphers.default` was such a switch, a public `@Volatile var` that four tests set in `@Before` and reset in `@After`; a test that forgot the reset broke the ones after it. The review of the code base ([#217](https://vikunja.wack-earl.com/tasks/436), finding A-2) asks for a rule before more singletons are written. This ADR is the rule, and ticket [#486](https://vikunja.wack-earl.com/tasks/486) applies it once, to `EncryptedSecrets`.

## Decision

- A new class takes what it depends on **by constructor**: the clock, the cipher, the dispatcher, the store, the executor.
- A singleton is only a **thin entry point** (`getInstance`, `default`) that builds exactly one instance. It holds no logic of its own.
- There is **no new public, mutable switch for tests** (`@Volatile var default`). A test builds the class itself, with fake dependencies. Where a test must replace the entry point (because the code under test reaches it through a production singleton such as `Settings.*`), there is one `internal` pair `replaceForTesting` / `resetForTesting`, like `PlaybackPositionStore.resetInstanceForTesting`.
- A function or class that needs the dependency takes it as the **last parameter with the entry point as default value**, so that existing callers compile unchanged.
- **No DI framework** (Hilt, Koin). That is not decided here; the owner decides it when a later step shows a need.

Examples in the code: `TrashStore(root, clock)`, `FolderPreviewLoader(...)`, `PlaybackPositionStore` (private constructor, thin `getInstance`), the `SecretCipher` interface, and `EncryptedSecrets(cipher)` with its `default` entry point.

Not examples (as of this ADR): the top-level `object`s and `Settings.*`. They are converted one per pull request, where a test gains from it, in follow-up tickets.

## Consequences

- Tests of a converted class need no global state and can run in parallel.
- A conversion changes no behaviour and no stored data; the thin entry point builds what the singleton built before.
- Until the callers of a singleton are converted too, tests that go through `Settings.*` still need the `internal` replace/reset pair.
- Later ADRs (for example the state model, [#478](https://vikunja.wack-earl.com/tasks/478)) use this format: title, status, context, decision, consequences.
