# QA safety net

Two layers keep the kind of defect that reached the user (a silent export, black saved frames, a crash on an Android version nobody
had tested, a stall that only a 16 fps clip showed) from reaching the user again:

1. **Host and JVM guards**, in CI on every PR: pure tests that fail the build. They cannot run a codec, so they pin what a program can
   see (tables, manifest, source patterns, simulations).
2. **`scripts/qa-smoke.sh`**, on a phone, before a release and after anything that touches decode, export, audio or the editor. It is
   not in CI. It exports and inspects real files, so it sees what the first layer cannot.

Rule (CLAUDE.md, Testing rules): every defect found on a device gets a regression test in the same PR, and a device-only defect gets a
check in the smoke runner. Add the row to the table below when you do.

## Running the smoke runner

```bash
# 1. Build the QA variant: a separate package next to the real app, so the user's app and project are never touched.
flock /tmp/gradle-build.lock ./gradlew :app:assembleDebug -Puveditor.appIdSuffix=qa
# 2. Run it (installs the APK, makes the synthetic media, seeds five projects, checks, prints a table). Needs adb, ffmpeg, python3.
scripts/qa-smoke.sh <adb-serial> --install            # about 3 minutes
scripts/qa-smoke.sh <adb-serial> --quick --install    # the 2 minute subset
scripts/qa-smoke.sh <adb-serial> --only FGS,UI-VER    # single checks (ids below)
scripts/qa/selftest.sh                                # no device: proves the assertions fail on broken files
```

Exit code 0 means every check passed (a SKIP is not a failure), 1 a check failed, 2 a refusal or bad usage, 3 the device is busy,
4 the screen is locked. The table is also written to `~/uvdata/qa-smoke/last-result.txt`; logs and the exported
files of the last run stay in that directory (big files never go to `/tmp`, which is RAM).

Safety, enforced by the script:

- Only a suffixed package (default `com.alforjadigital.ultimatevideoeditor.qa`). The unsuffixed app, which holds the user's project, is refused.
  The only package it ever uninstalls (`--reinstall`) or force-stops is the QA one. Nothing is `pm clear`ed.
- It takes `flock /tmp/pixel-device.lock` (`/tmp/tablet-device.lock` on a Huawei, where it installs with `scripts/huawei-install.sh`)
  for the whole run, and never taps unless one of its own windows has the focus. If `com.alforjadigital.mapas` is in front it exits 3 and
  leaves the phone alone. It refuses any phone on the protected-device list outright: glob patterns, one per line, in a file outside the repository (`~/.config/ultimateve/protected-devices`, or `QA_PROTECTED_DEVICES`), so the repository names no device; without that file it does not start.
- It sets no system property. It only reads `debug.uveditor.*` (hygiene check); `--fix-props` resets stale ones to empty.
- Synthetic media only (`scripts/qa/gen-media.sh`: H.264/HEVC, three PCM soundtracks, AAC, VFR 30 and 27 fps, 60 fps, HLG, a
  rotated file, photos, a frame-numbered clip). The device lives under `/sdcard/Android/data/<pkg>/files`.
- Wireless adb drops now and then: `adb mdns services`, then `adb connect <host:port>`.

## Language

The app is translated (Spanish so far), and the uiautomator flows and the helper scripts find buttons by their English text. They pin
the app to English themselves: `scripts/device-ui.sh` (`ui_launch`, used by `qa-smoke.sh`, `perf-editor.sh`, `perf-timeline.sh` and
`av-drift-test.sh`) and `scripts/full-export-ui.sh` run `adb shell cmd locale set-app-locales <pkg> --locales en` on Android 13+ (the
system's per-app language, for that package only), and on Android 12 write the app's own preference (`shared_prefs/language.xml`, tag
`en`) with `run-as` (a debug build). So a phone set to Spanish does not break them. By hand: Settings, Apps, the QA build, Language.
No debug property is involved (`DebugPropertyGuardTest`). The JVM tests are not affected: they run with `user.language=en` and
assert on `UiText.english()`.

Manual checks of the translation (not scripted, they need a person): switch the language in About and see the Projects screen,
New project, a dialog and the About screen change at once; start an export and read the notification in Spanish; on a narrow phone
and in landscape look for clipped or overflowing Spanish text (it is about 20 % longer); with AMOLED on, check the same screens.

## The checks

| Check | Defect | What it asserts |
|---|---|---|
| `HYG-1` | D5 | no `debug.uveditor.*` property is at an unsafe value: diagnostics (`export_perf`, `timeline_stats`, `atlas_bytes`) unset or 0; the removed switches (`decode_gap`, `export_enc_flags`, `export_cull`) unset or 1, because 0 turned a fix off in a build that still read it; anything unknown unset |
| `ENV-1` | D7 | the installed APK's versionName equals `gradle/version.properties` (a stale build invalidates the run) |
| `PROBE` | D6 | `HdrProbeDemoActivity`: when an HEVC encoder configures the exporter's own Main10 HLG format, `supportsHlgExport` says yes |
| `Q-FPS` / `M-FPS` | D5 | export of the seeded project: exact frame count, strictly increasing presentation times one frame apart |
| `Q-AUD-*` / `M-AUD-*` | D1 | the export has an audio stream and every clip's seconds are not silent (mean volume above -60 dB): PCM s16le, s16be, s24le, AAC in MP4, AAC beside VFR 30 / 27 / CFR 60 and HEVC |
| `Q-TAGS` / `M-TAGS` | D6 | SDR export is tagged bt709 / bt709 / bt709, limited range |
| `Q-SEEK` / `M-SEEK` | D5 | the engine log of the export has no `decoder stalled` and at most `6 x clips + 6` decoder seeks (a seek per missing frame is hundreds) |
| `EXP-BUDGET` | D5 | the mixed 30 / 27 / 60 fps, 16 s export finishes within 120 s (about 7 s on the reference phone) |
| `FGS` | D4 | the export, started like the dialog starts it, shows `isForeground=true` with a non-zero service type in `dumpsys activity services`, the app process survives, and the log has no `InvalidForegroundServiceTypeException` / `FATAL EXCEPTION` |
| `EXP-HLG` | D6 | an HLG export, when the device can: HEVC Main 10, hvc1, bt2020nc / arib-std-b67 / bt2020, tv range; the probe and the exporter must agree (probe says no but the export works, or probe says yes but the exporter refuses, both fail) |
| `Q-VERIFY` / `M-VERIFY` / `VERIFY-HLG` | D10 | the app's own post-export verification of the file it just wrote says `verified` (SDR projects and the 10-bit HLG export); `skipped`, `could_not_verify`, `warning` or no verification at all fail the run |
| `VERIFY-DAMAGE` | D10 | `QaExportActivity --es damage zero2mb|zerotail|garble` damages the finished file (the last 2 MB zeroed, the data of the last 45 frames zeroed, a burst of bits flipped in each of the last 45 frames) before the verification runs; the verification must say `warning`: `verified` (a corrupted file passed), `skipped`, `could_not_verify` or nothing fail |
| `EXP-ROT` | D9 | a clip with a 90 degree container rotation is exported turned exactly once: of the four orientations of the source the export matches the container's best, by 3 dB or more |
| `FRAME` | D2 | `FrameDemoActivity` saves six frames of a three-clip project (plain from mid-GOP, reversed, 2x): each JPEG is not flat and matches the same frame of the export (PSNR 40 dB or more) |
| `UI-FRAME` | D2 | real UI: open a project, tap "Save frame as image", the new JPEG in `Pictures/ultimateVE` is not flat and matches the first frame of the clip |
| `UI-DRAG-CLIP` | D8 | real touch (`scripts/qa/touch/Touch.java`, one finger with a hold, which `adb shell input` cannot make): in the seeded `QA drag` project the overlay clip is held for 0.9 s and dragged right (it must move, and stay selected), then dragged left with no hold (it must move back). Fails on 0.3.5, where a hold followed by a drag did nothing. Calibrated for a phone in portrait with the tray collapsed; SKIPs when the canvas or the project cannot be found |
| D9 | A media tray tile could not be dragged onto the timeline: the platform drag and drop never started from a tile on the owner's phone (and could not be started by injected touches), so only tap-to-add worked | `TrayDragMachineTest` (hold, slop, second finger, drop target from coordinates with the lane height and scroll, edge scrolling) and `TrayViewModelTest` (snap line) | `UI-DRAG-TRAY` |
| `UI-DRAG-TRAY` | D9 | real touch: in the seeded `QA drag` project the tray is opened, the unused asset's tile is held 0.5 s and dragged onto the overlay lane in free space (the clip must land on the overlay lane near the dropped frame and leave the base alone), then held again and dropped on the base lane at the cut between the second and third clip (the clip must be inserted there and the third clip must move by its length). Read from the saved `project.json`. Fails on 0.3.8, where the platform drag and drop did not start from a tile and nothing was placed. Calibrated for a phone in portrait; SKIPs when the canvas, the tile or the project cannot be found |
| `UI-VER` | D7 | real UI: About (overflow menu of the Projects screen) shows `Engine v<versionName>` under Version; the Projects screen no longer has a version footer. Not run on a device since the change |
| `UI-THUMB` | D3 | real UI: open a project of eight photo clips; no `uv_thumb` warning in the app's log, no "Could not generate thumbnails" / "No filmstrip" and no "media file(s) missing" banner on screen |
| `UI-EXPORT` | D6 | real UI: the export dialog of an SDR project preselects its own size; of an HLG project it offers and preselects "HDR (HLG, 10-bit HEVC)" (or says the device cannot, and the probe agrees) |

`scripts/qa/check-export.py` holds the assertions; `scripts/qa/selftest.sh` (in CI) feeds them good and deliberately broken
files: no audio, silent audio, wrong frame count, untagged colour, 8-bit "HLG", a clip rotated twice or never, a black picture, a
seek per missing frame. A check that cannot fail is removed or fixed.

The harnesses behind the checks are debug-only activities: `QaExportActivity` (exports a seeded `project.json` through the dialog's
own executor and foreground service), `FrameDemoActivity`, `HdrProbeDemoActivity`.

## The defects and their guards

| | What reached the user | Host / JVM guard (CI) | Device check |
|---|---|---|---|
| D1 | The base track exported with no sound: the clips' audio was uncompressed PCM (`lpcm`, `sowt`, `twos`, `in24`) in a MOV, which Android's extractor does not list, so the probe said `hasAudio=false` | `MovAudioScanTableTest` (every PCM flavour, four box layouts, track orders, 64-bit headers, damaged files, and files written by ffmpeg when it is installed), `MovAudioScanTest`, `mov_pcm_host_tests.cpp`, `LumaFusionPackageGuardTest` (volume 0 is -96 dB, audio kept) | `*-AUD-*` |
| D2 | "Save frame as image" saved completely black pictures | `NativeFrameRendererTest` and `StillFrameViewModelTest` (the flat-picture guard refuses a flat frame that has video), `still_math` in `export_host_tests.cpp`, `selftest.sh` (a black picture is flat) | `FRAME`, `UI-FRAME` |
| D3 | 43 photos reported "Could not generate thumbnails (IO_ERROR)" on every editor open: photos went through the video thumbnail path | `MediaKindGuardTest` (pictures are images, never video), `ThumbnailFailuresTest` (one message per asset), `thumbnail_host_tests.cpp` (the extractor's "unsupported" is not an I/O error and falls through to the image decoder) | `UI-THUMB` |
| D4 | The export service crashed the app on start on Android 17 (`InvalidForegroundServiceTypeException: Starting FGS with type none`, from androidx `ServiceCompat` 1.19.1) | `ExportServiceDeclarationTest`: `foregroundTypeFor(sdk)` is non-zero and declared with its permission for API 31 to 37, `ServiceCompat.startForeground` and the two-argument `startForeground` are banned | `FGS` |
| D5 | Full exports stalled or crawled with a seek per missing frame on 30 and 27 fps VFR clips in a 60 fps project (#118); a stale `debug.uveditor.decode_gap=0` silently disabled the fix and invalidated three hours of measurements | `decode_sim_tests.cpp` (exact .5 pts ties, 27 / 30 / 24 / 23.976 fps, VFR jitter, two decoders, each seeks once; the model also reproduces the old thrash), `DebugPropertyGuardTest` (the code reads only allow-listed properties, scripts reset what they set) | `*-FPS`, `*-SEEK`, `EXP-BUDGET`, `HYG-1` |
| D6 | HDR HLG export not offered on a phone that supports it: the probe used another `MediaFormat` than the exporter | none can configure a codec; `HdrExportSupport.kt` carries the reason in a comment | `PROBE`, `EXP-HLG`, `*-TAGS`, `UI-EXPORT` (the probe and the exporter must agree) |
| D10 | LumaFusion sometimes left the last frames of an export corrupted, and nothing told the user | `VerifyRunnerTest` (clean, lossy noise, truncated file, zeroed tail, last sample dropped, last GOP missing, decoder error, black or garbage tail, wrong picture, audio shorter, frame order, cancel, no decoder), `Mp4TablesTest` (files written by ffmpeg when it is installed, then truncated, zeroed, shortened), `SignatureMathTest` (the threshold table), `FrameSignerTest`, `ExportVerificationFlowTest`, `export_host_tests.cpp` (the native signature maths), `selftest.sh` (the verdict of the checker) | `*-VERIFY`, `VERIFY-HLG`, `VERIFY-DAMAGE` |

| D8 | A clip could not be dragged after holding it: the platform gesture detector stops reporting scrolls after its long press, and the long press toggled the clip, so holding a selected clip deselected it | `PressDragTest` (hold then move starts the drag, release without moving toggles, an unselected clip is selected by the hold) | `UI-DRAG-CLIP` |
| D7 | "Engine v0.1.0" hard-coded | `VersionWiringTest` (Gradle to CMake to `engineVersion()`, no literal), `engine_version_tests.cpp` built with the real versionName by `run-native-tests.sh` | `ENV-1`, `UI-VER` |
| D8 | Importing a package from the picker failed with EACCES: the reader reopened `/proc/self/fd/N` by path, which Android refuses for files served through FUSE | `PlatformPitfallsTest` bans `/proc/self/fd` and `/dev/fd` paths in Kotlin | **not covered** (see below) |
| D9 | The LumaFusion import turned clips twice: the decoder already applies the container rotation and `videoRotation` records the same orientation | `LumaFusionPackageGuardTest`, `LumaFusionImportTest` (no rotation is imported) | `EXP-ROT` |
| D11 | Opening a project whose footage is on a USB drive that is not connected crashed the app (`IllegalArgumentException: Failed to determine if <volume>:<path> is child of ...`, thrown by ExternalStorageProvider from `ContentResolver.openFileDescriptor` and not caught: only `FileNotFoundException` and `SecurityException` were) | `MediaAccessTest` (every provider-gone exception, including that exact message, becomes a typed `MediaImportException` / null / `IOException` at the one boundary `MediaAccess.kt`; a bug such as a NullPointerException is not hidden), `MissingVolumeOpenViewModelTest` (each failure kind opens the project with the files flagged missing, and nothing is playable before the check finished), `CrashReportTest` (rotation, five reports at most), then for the follow-ups `PreviewMissingMediaTest` / `MissingMediaCardTest` (the "Media missing" card exists only in preview requests), `ExportMissingMediaTest` (export is refused and no plan holds the card), `MediaLossViewModelTest` (drive pulled while open: marked once, one message, playback stops; Check again clears it), `MediaStatusSidecarTest` (hub count without rewriting `project.json`) | **not scripted** (needs a real removable volume): manual check below |
| D12 | No waveform on any clip once the timeline was scrolled away from its start (owner, 0.4.3: flat line, no envelope on V1 and V2 at 9:11): `waveSampleAtColumn` added the scroll to a column index that already includes it, so every column mapped past the clip's end and was skipped (since #165) | `uv_host_tests`: `testWaveColumnsOnScrolledViewport` (scroll 0 to 400000 px: the columns of a visible clip all have samples, in order, at the right place), `testWaveStates` (ready / silent / failed are told apart, a rate-0 pyramid and cache are rejected, the `uv_wave` line) | **not covered on a device**: the unscrolled demo harness never exposed it; check by scrolling a long clip far from 0:00 |
| D13 | Importing a project showed no progress, could not be cancelled and held the phone with no feedback (owner, 0.5.2: a multi-GB bundle froze the screen and nothing said what was happening; a bundle never reached the LumaFusion dialog) | `RepositoryImportProgressTest`, `BundleImportExecutorTest`, `ImportViewTest`, `HubImportJobTest` (total from the directory before the first byte, 256 KB chunks, cancel leaves nothing, quick import shows nothing, never on the main thread, one long job across movie, backup and import, errors per cause) | **not covered on a device**: the picker, SAF, the notification and the service need a phone; see the manual check below |
| D14 | 4K exports failed on a phone (1.4.5): "the decoder stalled at source frame 380". The editor's preview kept three 4K HEVC decoders open behind the export, which with the export's own two and its encoder left none: the next hardware decoder failed with `NO_MEMORY` and the software fallback stalled | `DecoderPlannerTest` (while an export runs the preview's plan closes every open decoder and shows or reports nothing), `ProxyManagerTest` (an export postpones the running proxy and starts nothing until it ends), `decoder_ladder_host_tests.cpp` (no software rung for 10-bit, HDR or above-1080p streams) | **not scripted**: export a project with three or more 4K clips from the open editor; the log must have no `NO_MEMORY` and no `decoder stalled` |

**Manual check, D13 ("import a big bundle").** On the suffixed QA build (not the user's app): 1. export a bundle with media of a project with
several GB, or use a LumaFusion `.lfpackage`. 2. Hub, top-right ⋮, Import, pick it. Expected: the picker closes at once and the list
answers; after a moment a dialog "Importing project: file 3 of 12: ..." with a bar, "1.8 of 7.4 GB, about 2 min left" and a speed; a
bar at the bottom of the list and a notification show the same. 3. Tap Hide, turn the screen off for a minute, come back: it went on.
Tap the bar: the dialog reopens. 4. Start another import or a movie export: it is refused and the message names the running job.
5. Cancel in the middle: within a second it stops, the list shows no new project, and the project folder has no `.import-*` folder
(and for a package the media folder has no new project folder). 6. Import again and let it finish: "Imported: <name> (7.4 GB, 14 media
files, took 4:12)" with Open and Close; Open goes to the editor. 7. Import the same bundle again: "Imported, with notes" and the
renamed "(2)" project. 8. Import a small `.json` project: only a message, no dialog flash. 9. Try a text file renamed to `.uvbundle`:
a readable error and nothing added. 10. Fill the phone (or choose a bundle bigger than the free space): the message names the sizes.

**Manual check, D11 ("unplug the USB drive, open the project").** On the suffixed QA build or the release: 1. open a project whose clips
are on the USB drive, close it. 2. Unplug the drive. 3. Open the project from the hub. Expected: the editor opens, the Missing media
banner lists the files, the preview and the filmstrips of those clips stay empty, no crash. 4. Tap Export: it refuses and names the
missing files. 5. Plug the drive in again and reopen the project: the files are found again. 6. Also unplug the drive while the project is
open and press play: the clip shows the dark "Media missing" card with the hatch and its file name (steps 3 and 6), the app stays up. About,
"Last crash report" must still say no crash was recorded. In step 3 the hub, before opening, shows "N missing" only after the project was
opened once with the drive out; opening it did not move it to the top of the list.

**Manual check, D11b ("pull the drive while the project is open").** On the suffixed QA build: 1. plug in the drive and open the project
with clips on it. 2. Press play (or scrub). 3. Unplug the drive. Expected: playback stops, ONE message "Media for <name> is no longer
available: reconnect the drive and use Relink or reopen the project" per file (not one per frame), the Missing media banner appears, the
preview shows the "Media missing" card for those clips, the audio of those clips is silent, no crash. 4. Tap Export: it is refused and names
the clips; "Save frame" on such a frame is refused too. 5. Plug the drive in, open Relink, tap **Check again**: the message says the files can
be read again, the dialog closes, the clips play, show their picture and sound again without reopening the project. 6. Unplug and plug in
once more: the message appears once again per loss. 7. Leave the editor: the hub shows the "N missing" label that matches the last state
and the project did not jump to the top of the list unless you edited it.

## What is not covered

- **D8 on a device.** A picker grant on a FUSE-served file needs the system document picker; the runner does not drive it. The guard is
  a source ban, which stops the known cause only.
- **D6 in CI.** Whether an encoder accepts a format is a property of the device.
- **The flat-picture guard on a live frame that is legitimately black.** It refuses it (a false positive by design).
- Audio quality, A/V sync (`scripts/av-drift-test.sh`), slow motion, repair and stabiliser (their own scripts), titles, transitions,
  4K, long GOP at 4K (`scripts/run-export-throughput.sh`), thermal behaviour, other Android versions than the one on the phone.
- The unsuffixed app on the phone: by design, nothing here touches it.
| D15 | A voice-over take recorded with a USB microphone had the video's sound over its start (the speaker's sound entered the microphone as soon as the timeline started) and could lose stretches when the editor was busy | `VoiceOverControllerTest` (the timeline is silent from the count-in to the end of a take without headphones), `MonitorOutputTest`, `MutedSnapshotTest`, `VoiceCaptureGuardTest` (audio priority, one-second buffer, the silencing wiring) | `scripts/qa/check-take.py <take.wav>` on a take pulled from the device; `selftest.sh` proves it fails on a burst at the start and on a gap. By hand, see RELEASE step 7 |
| D16 | A voice-over (or any WAV) played its first seconds out of order with stretches repeated ("edge 70 fusion motorola edge fusion"), on the preview and in the export: the raw PCM codec's output buffer is the memory of its input buffer, and the decoder queued the next inputs before reading the outputs, overwriting them | `VoiceTakePlaybackInstrumentedTest` (a WAV whose pitch steps every 100 ms is put on the timeline with and without a source-in and rendered offline: every 100 ms of the output must be the right 100 ms of the file; it failed with the fault and passes with the fix), `AudioPlaybackInstrumentedTest` | **device only**: run `ANDROID_SERIAL=<serial> ./gradlew :app:connectedDebugAndroidTest -Puveditor.appIdSuffix=qa -Pandroid.testInstrumentationRunnerArguments.class=com.alforjadigital.ultimatevideoeditor.engine.audio.VoiceTakePlaybackInstrumentedTest`; not in `qa-smoke.sh` (it has no instrumentation). Gradle reports exit code 1 on Android 17 even when every test passes: read the result XML |
| D17 | Photos could not be dragged onto a second video lane unless it was made first: the only 'new lane' target was the room above the top lane, a few pixels once the lanes fill the view, and the finger coming up from the tray never reached it | `TrayViewModelTest` (the row is shown from the start of a video drag, letting go on it makes the lane in one undo step, the lane under it is itself, leaving keeps it, cancel removes it, sound has none, the label at the finger), `DropTargetLatchTest` (steady target), `host_tests.cpp` (`laneHeaderText`) | — |
| D18 | Tap-to-add put media on whichever lane was touched last (a tinted header the owner never noticed), so it was never clear where a clip would land | `EditorViewModelTest` (imports land on the base whatever lane is selected), `TrayViewModelTest` (add at the playhead and to the end go into the base), `DropSequenceTest` and `TrayViewModelTest` (picked photos dragged together land in a row) | — |
| D19 | A file dragged from the tray onto a project with only the main track showed no '+' row and no indicator and landed on the main track: a drag on the timeline whose lift was lost (the view rebuilt under the finger) stayed open, the tray drag was refused silently, and a linked-folder file was still placed on release against the lanes without the row | `TrayViewModelTest` (a canvas drag left open does not stop a tray drag from showing the new-lane row and making the lane; a tile drag whose end never arrived is replaced by the next pickup; another app's files entering again keep their drag) | — |
| D20 | For the first frames of a video drag from the tray the indicator could name the wrong lane: the state adds the '+' row at once, the canvas draws it a few frames later, and the lane index the canvas reported was read against the state's lanes | `TrayViewModelTest` (before the row is drawn a hit means the lane the canvas had; a folder file let go then lands on that lane). Hits carry the lane id of the snapshot the canvas holds (`TimelineEngine.setSnapshot`) | — |
| D21 | Of two touching clips on an overlay lane, holding the left one and dragging it moved both: the right one was still selected (the clip dropped last), the long press added the held clip to it, and the drag carried the whole selection | `SelectionViewModelTest` (a held unselected clip dragged moves alone; in select mode the group goes), `PressDragTest` (`pickUpAlone`) | — |
| D22 | A tray tile marked Missing could not be removed: it has no preview (where Remove from project is), so a tap only said to relink it; removing it from the library still left it counted in the missing-files warning and on the Projects screen | `RelinkViewModelTest` (a missing file is removed with its clips and no longer counts as missing; Undo brings back its missing mark; the remove dialog marks a missing file so it offers Relink) | — |
| D23 | Two 4K60 HEVC layers stuttered and stopped for up to 25 s on a foldable test phone: decoders kept open for clips the playhead had passed chased their last frame, which the playing layers evicted, and decoded its GOP again every 250 ms; the cache was also split among them, leaving each playing layer 2 frames ahead | `uv_decode_budget_host_tests` (only drawn assets share the budget; a parked one has no window). On a device: `DebugPreviewActivity` scene mode (`--es scene a,b --es idle c`) logs `UVQA scene:` stalls and the `seek:` lines of the idle decoder (foldable test phone, 4K60 HEVC at 50 Mbit/s: the idle decoder sought 18 times in 10 s before the fix, never once playback started after it) | — |
| D24 | Phone video (variable frame rate, with frames missing from the stream) froze the preview: it drew only when every layer's exact frame was cached, so a frame the stream never produces stalled every layer of the scene, and left the preview black when it came before the first draw (reference phone: 68 stalls in 8 s for the clip alone, 115 with a 60 fps layer above it). A clip that failed to open once stayed hidden for the session | `uv_frame_choice_host_tests` (a missing frame shows the one before, a late one repeats a recent one, scrubbing shows the nearest), `OpenRetryTest` (a failed open is retried with a growing wait, reported once). On a device: `scripts/check-preview-scenes.sh` (stalls=0 for VFR alone, VFR under 60 fps, 30 under 60) | — |
| D25 | Every filmstrip thumbnail of a 640x360 HEVC file failed with CODEC_ERROR on the reference phone: the decoder cuts the last chroma plane to the visible rows (a 350720 byte buffer at stride 640, slice height 368), and the size check asked for whole padded planes (353280) | `uv_thumbnail_host_tests` (`yuvBytesNeeded` with the reference phone numbers). On a device: the UI-DRAG checks open a project with that file and show its filmstrip | — |
| D26 | Pictures referenced by a `file://` path (or from a provider that gives no media type) were probed as video, failed and showed as missing; `UI-THUMB` passed anyway because missing pictures get no thumbnail work and so no warning | `ImageTypeTest` (without a type the name decides) | `UI-THUMB` (fails on the missing-media banner) |
| D27 | An export left in the background froze and only a force stop ended it: a codec error from the encoder's `dequeueOutputBuffer` (a codec the system takes back for another app) was retried as a "buffers changed" notice, for ever | `export_host_tests.cpp` `codecErrorsEndTheDrainLoop` (`drainStep`: every error ends the loop and fails the export, which can then be retried) | none: needs another app to take the encoder |
| D28 | The paused preview kept the last picture where no clip was under the playhead: after an undo shortened the project, a title that no longer existed stayed on screen past the new end (the export and "save frame" give black there). `EditorSync` never sent the empty scene and `setScene` with no layers drew nothing | `PreviewStillTest` (`previewStep`: paused with nothing under the playhead shows the empty scene) and `host_tests.cpp` `testEmptySceneIsBlackWhenStill` (`render/empty_scene.h`: a still frame with nothing under the playhead is cleared; playback keeps its last frame over a gap, SPECS 5.3) | manual: add a title at the end, move into it, undo: the preview is black |
| D29 | Exporting a project with a dozen titles closed the app (OutOfMemoryError in `LayeredTitleDrawer.draw`): every title was drawn at canvas size (about 29 MB each at 4K) and all were held in the 256 MB Java heap before the engine started | `ExportTitlesOnDemandTest` (no title is handed to the engine up front; the picture provider draws each on request, within the engine's picture budget; a broken title still fails before the start) | manual: export a 4K project with many titles |
| D30 | The preview stayed black with the sound playing after another video app had been used with the editor in the background: the decoder of a clip stopped with a codec error, was left open, and the watchdog kept re-seeking it in vain (`failed=1` in its log line); the scene waits for every layer, so the layers above it were black too, until the app was restarted | `decode_sim_tests.cpp` `aStoppedDecoderIsToldApart` (a stopped decoder has its own code), `OpenRetryTest` (it is replaced at once, one that keeps stopping waits longer, never given up), `MediaLossViewModelTest` (silent while the file is readable) | manual: pause on a clip, use another app that decodes several 4K videos, come back and play: the picture returns |

## Release gate

Before any release: `scripts/qa-smoke.sh <serial> --install` (full, not `--quick`) on a device with the QA build of the release
commit; every row PASS; add the RESULT line to the log in `docs/RELEASE.md`. A failing check blocks the release until the app or the
check is fixed. Run `scripts/qa/selftest.sh` too if `check-export.py` changed.

## Adding a check

1. Reproduce the defect with a file or a project in `scripts/qa/gen-media.sh` / `make-projects.py`.
2. Assert it in `scripts/qa/check-export.py` (one line `OK ...` or `FAIL ...`) and add a broken input to `selftest.sh`.
3. Call it from `qa-smoke.sh` through `assert ID DEFECT "title" <subcommand> ...`, add its row above, and, if a JVM or host test
   can see the cause, write that test in the same PR.
