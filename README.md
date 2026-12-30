# Screenplay

You have a book as a PDF or a scan, and you want to hear it, not sit and read it. Screenplay is an Android app that turns a PDF or EPUB into an audiobook with a synchronised transcript. The reading and the speaking happen on the phone.

<img src="docs/img/shelf.png" width="300" alt="The shelf: three books, each with its author, title and listening progress">
<img src="docs/img/reader.png" width="300" alt="The reader: chapter text with one highlighted paragraph above the playback controls">

To use it:

1. Tap **Import** and pick a PDF or EPUB, or share one to Screenplay from another app. The search button finds public-domain books on Project Gutenberg.
2. Wait for the book to be made. You can start to listen before it is finished.
3. Play it and follow the text. Tap a paragraph to jump there. Set the speed or a sleep timer. Playback goes on from the notification and lock screen.
4. Swipe a paragraph right to write a note. Highlight a paragraph, or correct one that was read wrongly.
5. Share a book as one M4B, one M4A per chapter, an EPUB or a zip backup. You can also back up the library to Google Drive.

With a small AI model downloaded to the phone, it also summarises chapters and answers questions about the book. No text leaves the phone for this.

## What this is not

- Not a PDF viewer. You read the extracted text, not the page images.
- Not a cloud service. There is no account to make, except a Google account if you want the Drive backup.
- Only Latin script is read. Tables, columns and verse can come out wrong.
- A book with DRM cannot be imported.

[USE_CASES.md](USE_CASES.md#unsupported-or-known-limits) has the full list of limits.

## Contents

- `app/`: the Android app.
- `USE_CASES.md`: what the app lets a listener do, each use case linked to the tests that prove it, with the gaps at the end. `scripts/check-use-cases.sh` fails when a named test no longer exists or an id repeats, and `./gradlew testDebugUnitTest` runs it.
- `docs/`: the data formats, the OCR analysis and the Project Gutenberg rules.
- `scripts/`: test runners, emulator control, the catalogue builders and the screenshot script.

## Setup

Prerequisites: JDK 21, the Android SDK (`local.properties` holds `sdk.dir`) and Python 3. The app runs on Android 8.0 (API 26) or later.

```bash
scripts/install-gitleaks.sh      # the pre-commit hook needs gitleaks
git config core.hooksPath .githooks
./gradlew assembleDebug          # the APK is app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

To redraw the screenshots, build, then run `scripts/render-screenshots.py`. It needs `ffmpeg`, a `JAVA_HOME` and the SDK image `system-images;android-34;google_apis;x86_64`.

## Google Drive sign-in

Google accepts the sign-in only from a registered app. In a Google Cloud project, enable the Google Drive API, set up the OAuth consent screen with the scope `drive.file` and yourself as a test user, then create an OAuth client of type Android with the package `com.screenplay` and the SHA-1 of the key that signs your build. No key or secret goes into this repository.

## Tests

```bash
./gradlew testDebugUnitTest      # JVM tests; the command CI runs
./gradlew lintDebug              # Android Lint; CI runs it too. Kotlin compiler warnings already fail the build
scripts/ui-tests.sh              # e2e on a warm emulator that scripts/emulator.sh starts (quick boot) and stops after 30 idle minutes; set ANDROID_SERIAL to use another device
./gradlew pixel6Api34DebugAndroidTest   # same tests on a Gradle Managed Device
```

Lint, as CI runs it (`pins/lint/requirements.txt` pins the versions):

```bash
python3 -m venv /tmp/lint && /tmp/lint/bin/pip install --requirement pins/lint/requirements.txt
git ls-files '*.sh' .githooks | xargs /tmp/lint/bin/shellcheck --severity=warning
/tmp/lint/bin/actionlint
/tmp/lint/bin/ruff check --isolated --select E4,E7,E9,F,I,B,PLW .
/tmp/lint/bin/mypy --ignore-missing-imports scripts tools
```

The e2e tests use the real app, OCR, AAC encoder, player and share intent. Only speech is faked (`FakeSynthesizer`, a tone per word), because the `aosp_atd` emulator image has no speech engine. `RealSpeechTest` runs against the real engine and skips itself where none exists.

## How it works

The app renders each PDF page and reads it with on-device OCR (ML Kit). It removes running heads, footnotes and index pages, finds the chapters, and speaks the text sentence by sentence. The voice is Piper by default (about 23 MB, downloaded at the first import), or Kokoro, or the phone's own. The audio is encoded to M4A, and each paragraph keeps its start time, which keeps the text and the audio together. An EPUB skips the OCR.

## Licence

Mozilla Public License 2.0 ([LICENSE](LICENSE)). [LICENCE.md](LICENCE.md) explains why each tool and data source is allowed. Credits are in [NOTICE](NOTICE).
