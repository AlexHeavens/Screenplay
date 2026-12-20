# Screenplay

- Run: `scripts/ui-tests.sh` (e2e on an emulator); the app builds with `./gradlew assembleDebug`.
- Lint: `./gradlew lintDebug detektDebugAndroidTest` (detekt bans the test-state bypasses listed in `app/detekt.yml`). Kotlin compiler warnings and Android Lint findings fail the build; findings that predate this are in `app/lint-baseline.xml` (shrink it, do not grow it).
- Test: `./gradlew testDebugUnitTest`. Opt-in tests: `RealSpeechTest` (needs a real speech engine); `./gradlew pixel6Api34DebugAndroidTest` for the Gradle Managed Device.
- Lint: the three commands under Tests in `README.md` (ShellCheck, actionlint, ruff).
- Conventions: the `Lint` workflow runs the shared check (`AlexHeavens/ci-actions/conventions`, pinned by SHA; workflow pins and limits).
- Docs: `README.md` for setup, `USE_CASES.md` for what must keep working, `docs/` for the data specs and Gutenberg rules.
- Before each commit, check the staged diff for secrets. The pre-commit hook needs `git config core.hooksPath .githooks`.
