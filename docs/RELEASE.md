# Releasing ultimateVE

How a release is built, signed and listed. Nothing here needs an account with a third-party service to
*build*; publishing to a store is the maintainer's own step.

## Versioning

- **One place:** `gradle/version.properties` (`versionName=MAJOR.MINOR.PATCH`), as plain SemVer. There are no release candidates.
- **`versionCode`** is derived, never set by hand: `(MAJOR*10000 + MINOR*100 + PATCH) * 100 + 99`, as in the other apps, so `1.8.15` is
  `1081599`. Up to 1.8.14 it was not multiplied (10814). Minor and patch must be below 100.
- **Tags:** a release is the commit that sets the version plus a tag `v<versionName>`. The release workflow refuses a tag that does not match.
- The version is shown in **About** and written into local crash reports.

## Application id change (first release after 0.3.13)

The application id and namespace changed from `com.ultimatevideo.uveditor` to `com.alforjadigital.ultimatevideoeditor`. For Android
that is a different app:

- The new build installs **next to** the old one with its own data; it does **not** update it and does not see its projects.
- Projects move with the existing bundle export/import: **Export bundle for another phone** in the old app, import in the new one.
- The **signing key is unchanged**. Releases up to 0.3.13 stay under the old id; a store listing keyed to the old id needs a new entry.
- Release notes for that release must say this in the first lines, and `docs/USER_GUIDE.md` carries the same note.
- Debug QA builds are `com.alforjadigital.ultimatevideoeditor.<suffix>`; `scripts/qa-smoke.sh` refuses the unsuffixed id as before.
- Guard: `JniSymbolsTest` fails the unit tests when a Kotlin `external fun` and its `Java_...` symbol disagree.

## Building

```bash
./gradlew :app:assembleRelease :app:bundleRelease
# app/build/outputs/apk/release/app-release-unsigned.apk  (or app-release.apk when signed)
# app/build/outputs/bundle/release/app-release.aab
# app/build/outputs/mapping/release/mapping.txt            (keep it with the build)
```

The release variant is minified and shrunk with R8 (`app/proguard-rules.pro`). JNI classes, the callbacks the engine
calls by name and the `@Serializable` project models are kept. Keep the `mapping.txt` of every shipped build: it turns
a minified stack trace from a crash report back into readable names.

Gradle always leaves both **unsigned**.

## Signing

Releases are signed with the project's own key. Create it once and keep it somewhere safe and backed up: if it is lost, users have to
uninstall to update. Only the `sign` job of the release workflow sees it, and nothing of the project runs there. Secrets of the
repository (Settings, Actions, Secrets):

- `UVEDITOR_KEYSTORE_BASE64`: `base64 -w0` of the keystore, whose key has the alias `release`.
- `UVEDITOR_KEYSTORE_PASSWORD`, `UVEDITOR_KEY_PASSWORD`.

## CI

- **`ci.yml`** runs on every pull request: unit tests and a debug build, the native host tests, known vulnerabilities in the libraries, the
  analysis of the release APK and the search for secrets.
- **`release.yml`** runs on a tag `v*`: tests, lint, APK and bundle; signs the APK in a job of its own; publishes a release with
  `UltimateVideoEditor-<version>.apk`, its SHA-256 and the R8 `mapping.txt.gz` (`gunzip` it before `retrace`), and sends the bundle to
  internal testing in Google Play ([google-play.md](google-play.md)). A tag without signing secrets fails, so nothing unsigned is ever
  published. Run by hand, it is a dry run that publishes nothing.
- **`ffmpeg.yml`** runs by hand when the software-decoding fallback changes.

To publish: set `versionName`, add `## [X.Y.Z]` to `CHANGELOG.md` and `fastlane/metadata/android/<language>/changelogs/<versionCode>.txt`,
merge, then `git tag v<versionName> && git push origin v<versionName>`.

## Release checklist

1. `gradle/version.properties` bumped; `PLAN.md` and `docs/USER_GUIDE.md` match what ships.
2. `./gradlew :app:testDebugUnitTest :app:lintRelease` is green (the unit tests include `OfflineGuaranteeTest`: no
   network permission, no networking APIs, no tracking dependencies).
3. **Permissions review:** `aapt2 dump badging app-release.apk` lists exactly these `uses-permission` entries and nothing else:
   `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROCESSING`, `FOREGROUND_SERVICE_DATA_SYNC` and `POST_NOTIFICATIONS`
   (all for the export's foreground service and its notification, see `docs/PRIVACY.md`), `RECORD_AUDIO` (voice-over), plus the app's own
   `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` (added by AndroidX; it only guards the app's own receivers). `INTERNET` or any
   other permission appearing is a release blocker (`OfflineGuaranteeTest` checks the manifest source; this step checks the merged result,
   which can gain entries from a library). The manifest declares one service, `ExportService` (not exported).
4. **Size:** note the APK and AAB sizes below; investigate a jump of more than 10 %.
5. `THIRD_PARTY_NOTICES.md` lists every bundled library and its licence (it is packed into the app and shown in About).
6. `docs/PRIVACY.md` is accurate (it is packed into the app and shown in About).
7. A signed build is installed on the reference phone (test phone) and a smoke test is done: create a project, import a
   clip, split, play with sound, export, open About, tips shown once.
   **Device regression run:** build the debug APK with the QA suffix and run the scripted checks on a phone before tagging
   (`docs/QA.md` has the commands and what each check protects against):
   `flock /tmp/gradle-build.lock ./gradlew :app:assembleDebug -Puveditor.appIdSuffix=qa && scripts/qa-smoke.sh <serial> --install`
   (no `--quick`). Every row must be PASS (a SKIP needs a written reason); paste the RESULT line and the date in the log below.
   Any FAIL blocks the release until it is fixed or the check is shown to be wrong (and then the check is fixed).
   **Capture matrix (any change to the voice-over, the microphone or playback routing):** record a take of at least 5 s on a device, with the
   timeline playing a loud clip, in each of these setups the change could affect: the phone's own microphone through its speaker, a wired or
   Bluetooth headset, and a USB microphone with the speaker. Stay quiet for the first second. Pull each take
   (`run-as <qa package> cat files/projects/<id>/voice/<take>.wav`) and run `python3 scripts/qa/check-take.py <take>`; every take must be OK, and
   listen to the start and to a pause/resume seam. A setup that cannot be tested is written down as untested in the release log, not skipped.
8. Tag `v<versionName>`, run the release workflow, download the artifacts, check the checksums, keep `mapping.txt.gz`.
9. Store listing updated (below).
10. **Languages:** `lintRelease` and `TranslationsGuardTest` are green (every language has every string, same format arguments); on the
    reference phone switch the language in About and look at the Projects screen, an export notification and the longest Spanish dialog
    (`docs/QA.md`, "Language"). The app bundle keeps all languages in the base install (`bundle.language.enableSplit = false`).

Device regression log (`scripts/qa-smoke.sh`, one line per release):

| Version | Date | Device | Result |
|---|---|---|---|
| 0.3.2 (master 63ecc5c plus the QA runner and PR #134) | 2026-10-07 | reference phone | 29 passed, 0 failed, 0 skipped (3 min) |
| 1.8.7 (release branch, QA build) | 2026-12-11 | reference phone | 35 passed, 0 failed, 0 skipped; `check-preview-scenes.sh` 3 of 3 PASS |
| 1.8.8 (release branch, QA build) | 2026-12-11 | reference phone | 36 passed, 0 failed, 0 skipped (two runs: the screen locked after 27, the other 9 with `--only`); manual: pick and move on the preview, Appearance panel follows its clip, Titles tab, lengthened animated title |
| 1.8.9 (release branch, QA build) | 2026-12-11 | reference phone | 35 passed, 0 failed, 0 skipped (run twice, before and after the preview fix); manual: title lanes of an old project migrate in place, twelve-title lane sharing, lane reorder, Duplicate, typed exact values, paused preview black past the end after an undo |
| 1.8.10 (release branch, QA build) | 2026-12-11 | reference phone | 35 passed, 0 failed, 0 skipped; manual: a 4K project of 14 full-canvas titles exports with titles in the file (the previous build ran out of memory on it) |

| 0.5.13 (signed release, installed over 0.5.11) | 2026-10-17 | test phone (test phone), Android 16 | Manual smoke test, **`qa-smoke.sh` not run** (it needs a suffixed debug build, which is never installed on this phone): new project, import four photos, numbered tray selection and *Add*, lift to V2, drop a two-photo group into a cut of V1 (indicator, result, one-step undo), flags with name / note / colour, flag list tick / filter / share dialog, flag popup layout. No crash or ANR in the log. |

Size log (R8-minified, arm64-v8a only):

| Build | APK | AAB |
|---|---|---|
| Before minification (0.1.0, unminified release) | 30,142,527 bytes | n/a |
| 0.1.0 with R8 and resource shrinking (on master at #62 plus multicam) | 6,616,210 bytes | 7,843,562 bytes |

## Store listing (Google Play, English)

**App name:** ultimateVE

**Short description (80 characters):** Private multitrack video editor: edit, grade and export offline.

**Full description:**

> ultimateVE is a fast, multitrack video editor for Android built for people who want control over their footage and
> nothing else watching it. It works entirely offline: no account, no ads, no analytics, no network permission.
>
> Edit like on a desktop timeline:
> - A magnetic base track with free overlay tracks above it, and audio below.
> - Split, trim, move, overwrite, insert and group edits, with unlimited undo.
> - Drag and drop from a media tray, with a live indicator of what a drop will do.
> - A layout you can resize and arrange.
>
> Make it look and sound right:
> - Colour tools with waveform, vectorscope and histogram, curves, looks and 3D LUTs.
> - SDR and HDR (HLG) clips in one project, converted per clip.
> - Keyframes on position, scale, rotation, opacity and effect values, speed ramps, reverse and freeze frames.
> - Audio mixer with pan, EQ, noise reduction, loudness normalisation and ducking.
> - Titles with several layers, your own fonts, stickers, captions from subtitle files and animated caption styles.
> - Chroma key, masks, blend modes and a stabiliser.
>
> Share anywhere:
> - Export MP4 (H.264 or HEVC, HDR HLG when your phone supports it) with presets for YouTube, Shorts, TikTok and Reels.
> - Projects, EDL and FCPXML files stay yours: export a bundle and open it on another device.
>
> The privacy statement is in the app under About.

*Check each claim against the build being released before publishing; remove what is not shipped yet.*

**Category:** Video Players & Editors. **Content rating:** Everyone (no user-generated content sharing inside the app).

## Data safety form (Google Play)

- **Does the app collect or share any of the required user data types?** No.
- **Is all of the user data collected by your app encrypted in transit?** Not applicable (no data collected, no network).
- **Do you provide a way for users to request that their data be deleted?** Not applicable (no data leaves the device;
  users can delete projects and caches in the app, or uninstall).
- **Permissions declared:** `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROCESSING`, `FOREGROUND_SERVICE_DATA_SYNC` (a foreground
  service so an export keeps running when the user leaves the app) and `POST_NOTIFICATIONS` (its progress notification, optional).
  `RECORD_AUDIO` is only for recording a voice-over, asked when the user starts one; the take stays on the device.
  No network, location, contacts, storage or camera permission. The foreground service types are declared as
  `mediaProcessing` (media encoding); `dataSync` is only the type Android 12 to 14 offers and no data is synchronised.
- **Data handling statement:** all projects, media references and caches stay in the app's private storage on the
  device. Media files are read through the system file picker. Crash reports are text files stored locally and only
  shared if the user taps Share.

## Screenshots checklist

Phone (portrait), at least 4 and at most 8, 1080x1920 or larger, real content (use footage you own):

1. Project list with the New project sheet (aspect, resolution, frame rate, colour space selectors).
2. Editor: timeline with a base track, two overlay lanes, audio, and the preview.
3. Media tray open with the drop indicator while dragging a clip.
4. Colour tools with scopes visible.
5. Inspector with keyframes or the audio mixer.
6. Export dialog with a platform preset and the time estimate.
7. About screen showing the privacy statement.

Tablet (7 and 10 inch), if offered: the two-panel layout preset with the tray on the left.
Feature graphic 1024x500 and a 512x512 icon: the launcher icon is an original adaptive icon (three timeline clips and
an amber playhead on a deep blue gradient; layers in `res/drawable/ic_launcher_{background,foreground,monochrome}.xml`,
declared in `res/mipmap-anydpi/ic_launcher.xml`, with a monochrome layer for themed icons). All foreground content lies
inside the 66dp safe-zone circle (farthest point about 30 units from the centre of the 108 x 108 canvas), which
`IconGeometryTest` checks. Export the 512x512 Play icon by rendering the foreground over the background at 512 px (for
example with Android Studio's Image Asset tool or `rsvg-convert` after merging the two vectors); it has not been
rendered here, so look at it once at 48dp, 72dp and with a circular mask before publishing.


## Maintenance (from 1.0)

- **Versions.** `1.0.x` fixes bugs only; `1.x.0` adds features and keeps every saved project loadable (new project JSON fields are optional with a
  default, nothing is renamed or removed; `ProjectJson` tests keep an old file for each format). A breaking change waits for 2.0.
- **Stable releases.** A tag `v1.…` is published as a normal release (the workflow marks only `0.*` as pre-release). There are no release
  candidates: a change is tested on the reference phone as the signed build of the previous tag, then tagged.
- **Fixes after a newer minor exists.** Branch `release/1.0` from the last `1.0.x` tag, cherry-pick the fix, bump `gradle/version.properties`
  on that branch, tag from it. Otherwise fix on `master`.
- **Every fix** gets a regression test in the same pull request and an entry in `CHANGELOG.md`.
- **Dependencies.** Renovate opens the PRs (Saturdays). Merge a PR when CI is green, it adds no permission or network library, and
  `THIRD_PARTY_NOTICES.md` is still true; a dry run of the release workflow is
  needed for Actions and Gradle plugin bumps.
- **Security reports** follow `SECURITY.md`.
