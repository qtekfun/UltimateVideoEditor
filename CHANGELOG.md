# Changelog

Format: newest first. `1.0.x` releases only fix bugs; `1.x.0` releases add features and never break saved projects (older files load,
and fields added later are optional in the project JSON). The detail behind each decision is in `DECISIONS.md`.

## [Unreleased]

- A link to the source code, in Settings. The code is public again.

## [1.8.15]

- Built, signed and published from the project's own server.
- About no longer links to the source code nor to the online guide. The toolbar guide is still inside the app.

## [1.8.14]

- New package name: `com.alforjadigital.ultimatevideoeditor`. Android sees a new app: it installs next to the old one and does not take its data.

## [1.8.13]

- **The name in your language.** The name under the icon follows the phone's language: Editor de vídeo in Spanish.

## [1.8.12]

- **New app icon.** In the style of the other apps of the suite.

## [1.8.11]

- **The preview comes back by itself after using another video app.** Android can take the video decoder away from the editor while
  another app (a camera or another editor) needs it. The preview then stayed black, with the sound playing, until the app was
  restarted. A decoder that stops is now replaced at once, and the other layers stay visible meanwhile.

- **Shorter name on the home screen.** The icon on the home screen now says Video editor.
  The app keeps its full name, ultimateVE, in the system settings and inside the app.

## [1.8.10]

- **Exporting a project with many titles no longer closes the app.** Every title was prepared for the export at once, each the size
  of the whole picture, and a dozen of them used up the memory the app may use. Titles are now prepared one at a time as the export
  reaches them, like photos and stickers.

## [1.8.9]

- **Duplicate with one tap.** A **Duplicate** button in the toolbar copies the selected clip, with its look, animation and keyframes,
  right after itself and selects the copy: change the text of a duplicated title and the style stays. No multi-select needed.
- **Type an exact value.** Tap the number next to the Position, Scale, Rotation or Opacity slider and type the value (a comma or a
  point for decimals); it is one undo step.
- **The paused preview no longer shows what is not there.** Where no clip is under the playhead (a gap, or past the end after an
  undo shortened the project) the paused preview kept the last picture, such as a title already removed; it is now black, as in the
  export.
- **Titles are clips like any other.** There are only visual (V) and audio (A) lanes now: titles, captions, stickers, photos and
  videos share the V lanes, many per lane, and the lane order alone decides what is drawn on top, so a lane of titles can be moved
  below a lane of video and a title can be dragged to any V lane. A new title or sticker goes to a free spot (the selected lane, or the
  highest one with room) instead of adding a lane each time or cutting what was there: twelve titles at different times share one lane.
  Projects made with older versions open with their title lanes turned into V lanes in the same place, so nothing moves; LumaFusion
  projects keep each title on its own lane.

## [1.8.8]

- **Pick and move a picture on the preview.** Tap a photo, screenshot, sticker or the video of a lane above on the preview:
  it is selected and marked with its outline, and dragging moves it (pinch scales it, twist turns it). A tap where nothing is
  drawn lets go of it.
- **The Appearance panel shows its clip.** Opening a clip's appearance panel, or choosing another clip with it open, moves the
  playhead onto that clip when the preview was not showing it, so changes to its position or size are seen as they are made.
- **Longer animated titles stay on screen.** Lengthening a title with an in or out animation (or a photo or sticker with one)
  kept the out animation at the old end, so the title vanished early and the added time showed nothing. The animation now
  moves with the edge you drag, at either end, and shortening keeps it whole.
- **One place for titles.** "Add a title" and "Titles and text templates" are one **Titles** button, which opens the Titles tab:
  a plain title first, then the animated templates and your presets. A customised toolbar keeps a visible Titles button if it
  showed either of the old ones.
- **An export left in the background no longer freezes.** When the system took the video encoder back for another app while
  ultimateVE was in the background, the export stopped at its last percentage for good and only forcing the app to stop ended
  it. It now ends with an error that says so, and you can export again.
- **Pictures are no longer reported missing by mistake.** A picture opened through a path, or from an app that does not say
  what kind of file it shares, was read as a video, failed and was shown as a missing file. The file name now decides.

## [1.8.7]

- **No more black or frozen preview with phone video.** Videos recorded at a variable frame rate have frames missing from the
  stream. The preview waited for those frames: the picture froze, every other layer froze with it, and the preview could stay
  black. Now a missing or late frame shows the nearest picture already decoded, and the exact one replaces it when it arrives. A
  decoder that stops delivering is restarted after a second. A clip whose file failed to open is tried again instead of staying
  hidden until the editor is reopened.
- **Thumbnails of HEVC clips on some phones.** The timeline filmstrip of some HEVC videos stayed empty with a "No filmstrip"
  message on the reference phone. It shows now.

## [1.8.6]

- **Up-to-date building blocks.** The app is built with Kotlin 2.5, Compose BOM 2026.11.01 (Material 3 1.5), Android Gradle
  Plugin 9.5.3 and Gradle 9.9.2, against Android API 37.1. Sliders, bottom sheets and the tray's search field moved to the
  current Material and text-field APIs; they look and work as before.

## [1.8.5]

- **Smoother playback of several 4K layers.** Decoders kept open for clips the playhead had already passed kept decoding the
  last frame those clips showed, over and over, and took most of the phone's video decoder away from the layers on screen: two
  4K60 layers stuttered and could stop for seconds. Those decoders now rest until their clip is shown again, and the layers
  on screen get the whole frame cache.

## [1.8.4]

- **A missing file can be removed from the tray.** Tapping a tile marked **Missing** now asks whether to remove the file from the
  project (with its clips, in one undo step) or relink it, instead of only saying it is missing. A removed missing file no longer
  counts in the missing-files warning or on the Projects screen.

## [1.8.3]

- **Holding a clip and dragging it moves that clip only.** If another clip was selected (the one you added last, for example), holding a
  different clip and dragging it moved both. Hold and lift still adds a clip to the selection, and in select mode the group moves together.
- **Remove one file from the project.** In the media library each file has **Remove**, and the preview of a tray tile has
  **Remove from project**: after asking, the file leaves the project together with its clips on the timeline, in one undo step.
  **Remove unused** no longer refuses files that Undo could still bring back: they are removed too, and Undo restores them.
  The files on your device are never touched.
- **Dragging from the tray always shows where the media lands.** After some gestures on the timeline, the next drag from the tray showed no
  **+** lane and no indicator, and a file from a linked folder then landed on the main track instead of a new lane. The tray drag now always starts.
- **The indicator is right from the first moment of a drag.** Just after picking up a video, the indicator could briefly mark the lane above or
  below the one under your finger.
- **The tray beside the preview can be made as wide as you like.** In the layout with the tray next to the preview, its divider no longer
  stops at less than half the screen: it goes on until the preview is a small strip.

## [1.8.2]

- **Photos and clips onto a new lane by dragging.** While you carry media from the tray, the timeline shows an empty lane marked **+** above the top
  video lane: let go on it and the media gets its own new lane, in one undo step. It is there for the whole drag (scroll up to it if needed) and goes away
  if you do not use it, so you no longer need to make a lane first.
- **See where it lands before letting go.** A label above the carried tile says the lane and what letting go does: "V2 · Overwrite", "V1 · Insert",
  "V2 · Place", "New lane" or "Let go to cancel". Nothing changes until you lift your finger.
- **Several photos onto a lane in one gesture.** With **Select several** on in the tray, hold one of the numbered files and drag: they all come
  along (the tile shows how many) and land in a row, in the order you numbered them, where you let go: a cut of the main track, an overlay lane
  or the new lane. One undo step.
- **Adding with a tap is predictable.** The **+** on a tile, **Add at the playhead**, **Add to the end**, **Add N** and imports put videos and
  photos into the main track and sound onto the first audio lane. Before, they went onto whichever lane had been touched last, which the screen
  barely showed. Other lanes are reached by dragging.

## [1.8.1]

- **Smoother 4K playback while editing.** Timeline thumbnails are no longer decoded while the preview plays (those already made still show; the rest
  appear when you stop), so cutting a clip during playback no longer stalls the picture for a second on long 4K files.
- **Proxies of long 4K clips finish.** A proxy is made in pieces of 20 seconds and joined at the end. When playback, low memory or an export interrupts it,
  it carries on from the last finished piece instead of starting again from zero, also after the app is closed. A proxy pauses while the preview plays and
  carries on when it stops.

## [1.8.0]

- **More transport buttons.** Go to start and go to end, one frame back and one frame forward, and loop playback, next to previous / play / next. The jumps
  and the frame steps stop playback, like the clip boundary buttons. Loop plays the whole project again from the start until you pause; it is off while a
  voice-over is recording. In a narrow window start and end always stay and the frame steps leave the bar first.
- **A clip no longer moves when you touch the preview by accident.** Dragging, pinching and twisting on the picture edit the selected clip only while
  **Transform on the preview** is on: the round button at the top right of the picture. A ring and cross mark the clip, and it turns off when you select
  something else. The inspector sliders work as before; a selected title layer still moves without the button.
- **The media tray shows much more.** One row of controls (Import, search, Filter, Select several, View) instead of a search box, buttons and chips that took
  half the panel, and 16:9 tiles in three sizes, also by pinching, kept for next time. On a phone at half height that is about four rows of small tiles or
  two and a half rows of medium ones with names, where one row of squares showed before. The Folders tab uses the same row.

## [1.7.2]

- **Voice-overs and WAV files played their first seconds in the wrong order.** The start of a take was heard repeated and out of order ("edge 70 fusion motorola edge fusion"), in
  the preview and in the export; the recording itself was always fine. The decoder for raw PCM fed the next block of the file before the previous one had been read out, and the codec
  reuses that memory. It now feeds one block at a time for raw PCM. Takes already recorded play correctly with no action needed.
- **A fast swipe on the timeline no longer runs to the end of the project.** A flick carried the content `velocity / 4` pixels, with no limit, so a quick flick while
  looking for a spot crossed many screens and stopped at the end. A swipe now carries the timeline at most one screen; swipe again to go further. Slow swipes are unchanged.
- **"Record again" now replaces the take.** It used to leave the previous take on the timeline and put the new one on another audio lane, so both voices played at once
  and sounded doubled and out of step. Record again now takes the last take back and starts from the frame it started on.

## [1.7.1]

- **Voice-over takes no longer pick up the video's sound.** Without headphones, a headset or a Bluetooth output the timeline is silent from the count-in to the end of the
  take, so the microphone (the phone's or an external one) records only the voice; the count-in says so. Measured on a tablet: the sound that came in at the start of
  every take (a peak of 7000 over a background of about 100) is gone. With headphones the timeline plays as before.
- The microphone thread now runs at audio priority with a one-second buffer, so a busy moment of the editor cannot leave a gap in the take.

## [1.7.0]

- **Internal: guards against code drift.** `ArchitectureGuardTest` fails the build when a Kotlin file passes 800 lines or a C++ file 1500, when `domain/`
  imports Android, Compose, `ui`, `engine` or `data` types, when JNI appears outside `engine/`, or when a new `ui/` file reaches into `data/`. Current exceptions are
  listed in `app/src/test/arch/` and the lists can only shrink. `docs/ARCHITECTURE.md` section 6 now describes how to add a feature in that structure.
- **Internal: JVM screenshot tests.** A first Compose screenshot test (the transport row at 320 dp with font scale 2.0 and at 411 dp) runs with the unit tests,
  using test-only libraries and no network. `-Puveditor.recordScreenshots` re-records the images. No change for users.

- Internal: `EditorViewModel` is now a thin router. Each editor feature (transport, autosave, selection, dragging, markers, audio tools, appearance and
  effects, titles, placement and import, relinking, library, exports...) lives in its own handler class under `ui/editor/<feature>/`, behind a small `EditorHost`
  interface, and the editor's state and intents are split into `EditorState`, `EditorContract` and `EditorUiState`. No behaviour or screen changes.

- Internal: `EditorScreen` is split into one file per region (tool row, dialogs, preview and timeline areas, workspace, effects, controllers); no change for users. See `DECISIONS.md`.

## [1.6.1]

- **A clearer voice-over.** The record button is now a microphone in the tool row (it left the Audio tab of the media tray), and recording has its own bar right above
  the play button, in every layout, instead of a red band above the preview. It is neutral and compact: the recorded time, a level meter that moves as you talk, and round **Discard**,
  **Pause** and **Stop** buttons with their names under them (Discard asks first for a take longer than three seconds; on a narrow screen or with a large font the buttons take a row of their own). Pause stops the video and the microphone together and **Resume** goes on from the same moment; the play button
  of the transport now pauses and resumes the take instead of ending it, and the take still ends when the video reaches its end. Once the take is on the timeline the panel
  offers **Undo** and **Record again**. The panel says why the microphone is needed before Android asks, keeps the screen on while recording and wraps its buttons for large
  fonts and narrow windows. Leaving the editor while recording or paused keeps what you recorded.
- **The editor no longer comes out cut off in small windows.** In split-screen, sideways on a phone, on a folded phone or with a large font or display size,
  the top bar, the play controls and the toolbar rows fit: what does not fit moves into a **More actions** menu (Help, Layout and Redo first; frame save, zoom
  and Fit in the play row), the project name is shortened, the timecode gets a compact form, and the controls scroll instead of squeezing the picture and the
  timeline below a usable height. The chips that appear over the timeline no longer overlap, and the marker card scrolls in a short timeline.
- **Panels fit the window.** The media tray, its Folders tab, the clip preview and the sheets and dialogs of the editor no longer lose controls when the window is
  short or narrow (a phone sideways, split screen, a foldable) or the text is enlarged. The bottom tray takes a share of the window height and always leaves
  room for the picture and the timeline; its search, Pick and List buttons wrap, its tabs scroll, and long sheets (cut silences, library, flag list,
  templates, reframe, captions, multicam) scroll instead of running off the screen.

## [1.6.0]

- **Record a voice-over.** In the Audio tab of the media tray, **Record a voice-over** counts in three seconds, records the microphone while the video plays from the
  playhead and, on Stop, adds the take on an audio lane that is free for its whole length (or a new one), so it never overwrites your music; one undo removes it.
  The microphone permission is asked for the first time you press the button, never at start, and if you refuse, the phone's own recorder can be used instead.
  The recording is a sound file in the project's folder on your phone; nothing is sent anywhere. Use headphones.

- **Preview a clip before adding it.** A tap on a tile of the media tray (Media, Audio and Folders) opens a preview: play it, jump to any moment, mute or repeat it
  and read its details, then add it at the playhead or to the end. It also works for a file of a linked folder that is not in the project yet. The **+** on a
  tile still adds at once, and a switch in the Layout sheet (**Tap on a clip previews it**) brings back the old tap that adds. The preview is not available
  while a movie is being exported, because the export needs the phone's video decoders.

- **Link a folder and pick your footage from its own tree.** The media tray has a new **Folders** tab: link a folder once (for every project) and
  browse it with its subfolders, a path bar, search, filters and numbered choice, adding clips straight from it. A clip joins the project only when you
  use it, referenced where it is, never copied; one already in the project is marked and not added twice, even if it was imported another way. The
  app only reads the folder. Importing separate files still works as before. You can hold a file and drag it onto the timeline, see its length in the tile, order the
  files by name, date or size, and the tab opens in the folder you left. In the missing-media window **Search linked folders** looks for the missing
  files in all of them at once. Android does not let an app use a whole storage or the Downloads folder, so link a subfolder.

## [1.5.0]

- **The editor uses the room of a tablet or an open foldable.** There are now three arrangements, chosen for each window shape the first time
  you open it and changeable in the Layout sheet (*Arrangement*). *Stacked* is the old one: the picture above the timeline. *Workbench* puts the
  media tray and the inspector in a band beside the picture and the timeline under it across the whole width. *Side by side* puts the picture on
  the left at full height with the controls and the timeline on the right, for a wide, short window such as a phone sideways (the tray starts folded
  there). A foldable standing half open follows its hinge: stacked with the divider at the middle when the hinge lies across, side by side split
  at the middle when it stands upright. Each window shape and posture keeps its own layout; layouts you saved before stay stacked.

## [1.4.6]

- **4K exports no longer stall on phones with few video decoders.** While a video is exported the editor's preview lets go of its decoders
  (titles and photos are still shown) and no proxy is made, so the export gets every hardware decoder. On some phones the preview's
  decoders left none for a 4K export with several clips, and it failed with "the decoder stalled". The preview comes back when the export ends.
- **A video the phone's software decoder cannot read is no longer handed to it.** 10-bit, HDR or larger-than-1080p video used to fall
  back to it and stall; the export now first frees the decoders the current frame does not use and tries again, and otherwise says plainly
  that no decoder could be started.

## [1.4.5]

- **Deleting a clip from the base track no longer cuts the clips above it.** Clips on the other tracks are tied to the moment they start: one
  that starts after the deleted clip moves back with the base (B-roll stays with its A-roll), one that starts earlier or over it stays whole
  where it is. If a clip that stayed now runs into one that moved, it is shortened to end where that one starts. The clip's own linked audio
  still goes with it. (1.4.3 only fixed this for the scissors.) Auto cut and empty template slots still remove the range from every track.

## [1.4.4]

- **Proxies no longer compete with the preview.** No new proxy starts while the preview plays, and when the system warns it is short of memory the
  running proxy is put back in the queue and the queue waits two minutes. This avoids the app being closed by the system when a 4K preview and a
  proxy ran at once.
- **The preview sizes itself to the device.** The decoded-frame cache was a fixed 1 GiB, meant for high-end phones. It is now 96 MB on phones
  with 3 GB or less (or flagged low-RAM), 256 MB up to 6 GB and 512 MB above, with two, three or four preview decoders at most. When free memory
  runs low the cache shrinks to a half or a quarter for a minute, and proxies step back too.
- **The "new video track" drop target stays put.** While dragging a media item or a clip toward a new video track, the target no longer
  opens and closes again on its own when the timeline grows by a row or the finger jitters.

## [1.4.3]

- **The screen stays on while the preview plays.** It no longer turns off in the middle of a playback; paused or idle it times out as usual.
- **Playing the preview stops other apps' music.** The preview takes audio focus when it starts and gives it back when it stops. If another app
  (a call, other media) takes focus, the preview pauses. A short duck is ignored.
- **Cut works with nothing selected.** The scissors button was greyed out until a clip was selected, so the "cut every lane under the
  playhead" behaviour could not be reached from the toolbar. It is always enabled now. Cutting a selected base clip never touches the
  lanes above it (covered by new tests).
- **Photos and stickers look cleaner in the preview.** Pictures are drawn with mipmaps, so a still shown smaller than its texture (a 4K project on
  the phone screen, a scaled-down clip) no longer shimmers. A portrait photo on a landscape canvas (and the reverse) is now decoded close to the
  size it is shown at, instead of up to three times larger. Stickers are drawn at twice their size, so they stay sharp when scaled up.

## [1.4.2]

- **The cropped picture after a rotation goes away sooner.** The surfaces are rebuilt as soon as the view has kept its size for a few frames,
  instead of after a fixed wait.

## [1.4.1]

- **Rotating back to portrait no longer leaves the preview and the timeline cropped.** The system could keep the size of a frame in the middle of the
  turn animation for both surfaces. Once the turn settles they are now rebuilt at the final size. (1.3.1 did not fix it.)

## [1.4.0]

- **Zoom to detail (optional).** A switch in the layout sheet adds a button next to Fit, and a double tap on the time ruler, that zoom the
  timeline all the way in to single frames around the playhead (or the tapped point) and, pressed again, back out to the whole project.
  Off by default.

## [1.3.1]

- **The preview and the timeline no longer stay cropped after rotating.** Going back to portrait could leave both drawn in a third of the
  width. A resize now takes the preview's window surface again, as the timeline already did, and the timeline does it on every size callback.

## [1.3.0]

- **HDR footage no longer dazzles next to photos and SDR video.** HLG and PQ clips are measured in the background (a dozen frames of the original,
  once per file) and, when their everyday content (skin, walls) is brighter than the 203 nit reference white, dimmed to it, never by more than
  one and a half stops and never brightened. The gain is applied to the source before effects, in the preview and in the export alike, and
  also before the tone map in an SDR project. Project setting "HDR brightness" (Comfortable, the default, or Original) and a per-clip line
  "HDR level: -0.8 steps (auto)" with a switch in the inspector.
- **Ultra HDR photos keep their gain map in an HDR project.** The photo is made into its HDR picture (HLG, white at 203 nit) instead of its
  SDR rendition; photos without a gain map and every photo in an SDR project are shown as before.

## [1.2.2]

- **Cutting with several clips selected no longer empties the lane.** After a cut only the parts that were cut stay selected, so deleting one
  piece leaves the other selected clips alone.

## [1.2.1]

- **Dragging several selected clips from a clip's edge moves them all.** It used to trim the clip you grabbed.

## [1.2.0]

- **Selected clips move together to wherever you let go.** Base clips can be dragged to an overlay lane (the base closes behind them); dragging above
  the top lane makes new lanes; a group with base clips can also be dropped into a cut of the base.
- **Select mode scrolls.** Dragging empty space no longer draws a rectangle: taps select, drags scroll.
- **The lane new media goes to follows the selected clip** when it changes lane.

## [1.1.0]

- **Spanish everywhere.** The media tray, library, captions, titles, multicam, proxies, templates, scopes, stickers, frame saving, the first-run
  tips, the toolbar guide, the privacy statement, the labels on the timeline and the error and report messages of the lower layers are translated.
- **Drop mode button** (Auto / Insert / Overwrite) in the tool row; overwrite works for a group of clips too (see 1.0.1).
- **Flag list** exports Markdown (`- [ ] 00:00:12:05 · name: note`), a `.md` file or CSV.

## [1.0.1]

- Drop mode button, group overwrite on the base track, Markdown flag list, flag popup layout, privacy scrub of the repository.

## [1.0.0]

First stable release. Same code as 0.5.13 plus the maintenance documents (this file, `SECURITY.md`, the support policy in `docs/RELEASE.md`).

## 0.5.x (highlights)

- **0.5.13**: flag popup colours no longer squeezed; flag list group names capitalised.
- **0.5.12**: drop a selection of overlay clips (photos on V2) into a cut of the base track together, in order, in one undo step; the
  playhead goes to the end of what was inserted; the media tray's *Select* mode numbers the media you pick and *Add N* inserts them in
  order; the flag list has its own toolbar button.
- **0.5.11**: flag list (shot list): tick flags as shot, group by colour, filter, share as checkbox text or save as CSV.
- **0.5.10**: the preview follows a proxy that finishes (and shows the HDR / SDR proxy label).
- **0.5.9 and 0.5.8**: HDR proxies (HLG 10-bit), paste asks Content or Style, clip volume button, drag axis lock.
- **0.5.0 to 0.5.7**: projects screen in library style, relink by folder scan, missing-media placeholder, sticky markers, Spanish
  translation of the editor, bundle export / import with progress, Dependabot.

## 0.4.x and earlier

0.4.0 renamed the application id to `com.qtekfun.ultimatevideoeditor` (projects of the old app move with a bundle export / import).
0.3.x added the native timeline waveform redesign, fades and the volume curve, detach audio with links, insert / overwrite drag and the
QA smoke runner. Earlier versions built the editor, engine, export, audio, colour and HDR pipelines (see `PLAN.md`).
