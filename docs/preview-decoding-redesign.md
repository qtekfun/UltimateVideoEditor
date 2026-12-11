# Preview decoding: redesign

Status: phase 1 is implemented (frame choice, preview watchdog, retried opens; SPECS 5.4). Keeping a layer on screen while
its decoder is reopened moved to phase 2, with the planner. Phase 0 measurements are in `docs/QA.md` (D24) and
`scripts/check-preview-scenes.sh`.

## Why

Users see three failures in the editor preview:

1. **Black or frozen picture.** Some clips never show at all, or the preview stops on one picture while the playhead moves on.
2. **Several 4K layers do not play.** One layer that the hardware cannot keep up with freezes the whole preview (1.8.5 removed one cause: decoders of clips no longer on screen).
3. **Behaviour nobody can predict.** The decoder is a polling loop whose rules grew one fix at a time: `needsSeek`, the unavailable-frame set, the pending map with two timeouts, the 250 ms re-check and the gap rules. Each fixed a real stall, but no one can say what it does in a new case.

## What the code does today, and where it breaks

| Path | Today | Failure it causes |
|---|---|---|
| Draw rule (`PreviewEngine::maybeDraw`) | Draws only when **every** layer's **exact** frame is in the cache. | A frame the stream never produces (variable frame rate phone video, a 30 fps clip on a 60 fps timeline, an open GOP after a seek) is waited for forever. If that happens before the first draw, the surface stays cleared: **black**. One late layer freezes every layer. |
| Lost frames | The export has a stand-in rule (`pickSourceFrame`) and a watchdog (`recover()` after no progress). The preview has neither. | A frame the image reader dropped, or a codec that stalls after a flush, leaves the preview waiting until a 5 s hard timeout. Often it waits for ever, because a new target resets the wait. |
| Opening (`EditorPreview.prepare`) | A layer whose asset is still opening is left out of the scene. A failed open drops the layer for the rest of the session. | Layers flash out while files open. A clip that failed once stays missing until the editor is reopened. |
| One decoder per **file** | Two layers that use the same file (picture in picture of one clip, a clip and its copy on another track) share one decoder. Each `setTarget` overwrites the other. | The decoder jumps between two positions and seeks every frame, so neither layer draws. |
| Decode loop | Polling: 5 ms output waits, 2 ms back-pressure waits, a 250 ms re-check, one frame in flight. | Hard to reason about. Throughput is capped by one round trip to the render thread per frame. |
| Capacity | `DecoderPlanner` counts instances (at most 4) and ignores resolution and frame rate. | Four 4K60 decoders "fit" but the chip can only decode about two in real time. |

## Goals

- **Never black** while some picture of the clip can be decoded: show the nearest picture we have, then the exact one when it arrives.
- **Degrade, do not freeze.** A layer that is late repeats or skips its own frames. The other layers and the playhead go on.
- **One policy, tested on the desktop.** Every decision (seek or not, which frame to show, when to give up on a frame, when to catch up) is a pure function or a pure state machine with host tests and a deterministic simulator. The NDK code only carries the decisions out.
- **Same core for preview and export.** The export already learned these lessons; the preview reuses them instead of copying them.
- **Bounded resources:** decoders, frame memory and decode time per second are planned from what the device reports.

## Design

### 1. Frame choice per layer (fixes black and freeze)

`FrameChooser` is a pure function, host-tested. For each layer it is given the wanted frame, the frames cached for that layer, the frames the stream is known to lack, the frame last drawn, and whether playback is running. It returns one of:

- **Exact:** the wanted frame is cached.
- **Stand-in:** the stream will never produce the wanted frame, so use the nearest earlier cached frame, else the nearest later one. This is the export's `pickSourceFrame`, moved to `decode/` and shared.
- **Late:** the frame is still coming. While playing, show the newest cached frame at or before the wanted one, within a tolerance of a few frames, and count it as a late frame. While scrubbing or paused, show the nearest cached frame now and redraw when the exact one lands.
- **Nothing yet:** the layer has no picture at all (it is opening). Draw the rest of the scene and leave a placeholder for this layer only.

`maybeDraw` draws whenever every layer has something to show. `stalls` then means "nothing new to draw", and a new counter, `late frames per layer`, says which layer is behind.

### 2. Watchdog in the preview

This works like the export's `fetch()` loop. If a layer's wanted frame has made no progress for a set time (shorter while playing), the engine calls `recover(frame)` on that layer's decoder. If that does not help, it reopens the decoder. If the reopen fails, it reports the error and holds the last picture. A recover does not restart the timer for the same wanted frame, so a moving playhead cannot hide a stalled decoder.

### 3. Decoders belong to layers, not to files

The native key becomes **(asset, slot)**: two layers that show the same file at the same time each get a decoder. The planner counts these decoders against the budget. When both layers want frames that are close (within the look-ahead), they share one decoder. This is a plan decision, made in the pure planner.

### 4. Decoder core: a pure state machine plus thin drivers

- **`DecodeMachine` (pure C++, host-tested).** Its input events are: target or window changed, input buffer free, output produced (pts, size), end of stream, flush done, frame delivered or lost, timer fired. Its commands are: seek (previous sync / next sync), queue sample, release output (render or drop), mark a frame unavailable, report an error. Today's rules move into it explicitly: `needsSeek`, the gap and end-of-stream rules, the in-flight limit, and the catch-up policy below.
- **MediaCodec driver.** It uses MediaCodec in **asynchronous mode** (`AMediaCodec_setAsyncNotifyCallback`) on its own looper thread. There is no more polling: work happens when the codec has an input or output buffer, or when the target changes.
- **FFmpeg driver.** The same machine, with a synchronous decode call.
- **The existing simulator** (`decode_sim_tests.cpp`) drives the real `DecodeMachine` with a fake codec instead of a copy of the algorithm. It gains these scenarios: variable frame rate, a 30 fps clip on a 60 fps timeline, an open GOP, a dropped reader image, a codec that never outputs after a flush, two layers of one file, a decoder slower than real time, and scrubbing back and forth.

### 5. Catch-up when the hardware cannot keep up

If a playing layer falls further behind than a threshold, the machine stops decoding frames it can no longer show. It seeks to the next sync frame at or after the playhead plus the expected seek time, and the frame chooser holds the last picture meanwhile. Hysteresis (a minimum time between catch-ups, and a minimum distance) keeps this from looping. Today's `needsSeek` livelock note becomes a test case. This turns "freeze" into "lower frame rate for that layer".

### 6. Capacity planning from the device

`DecoderLimits` also reads the codec's performance points (`MediaCodecInfo.VideoCapabilities.getSupportedPerformancePoints`, API 29+), which give macroblocks per second at a given size and rate. The planner sums the load of the layers under the playhead (width × height × fps) against what the chip covers. If the layers do not fit, it first shortens the look-ahead, then uses a proxy when there is one, and finally tells the user which layers are over the limit. This is the "decoder limit" message, with a real reason.

### 7. Frame delivery

The image reader keeps one frame in flight (`kMaxInFlightFrames = 1`; the reader drops undrained images). Instead of the render thread draining it when a callback posts a task, the decoder signals the render thread directly and the blit happens in the same render-thread turn. Measure first. If the round trip is not the bottleneck on device, this step is dropped.

## Plan and releases

Each phase is a PR that works on its own. Each comes with host tests, a scripted device check, and its own release.

| Phase | Content | Fixes | Device check |
|---|---|---|---|
| 0 | Reproduce on the reference phone. Build a library of synthetic clips (variable frame rate, 30 fps on 60, open GOP, 4K60 HEVC, 10-bit HLG). Add a debug scene check that counts black draws, late frames and stalls per layer. | Nothing yet: it proves the causes. | `DebugPreviewActivity` scene mode, extended |
| 1 | Frame chooser (shared with export), the preview watchdog, and layers kept while opening. | Black and frozen preview. | The same clips: no black draws, no stalls longer than the watchdog |
| 2 | Decoders per (asset, slot). | Two layers of one file. | Picture in picture of one clip |
| 3 | `DecodeMachine` plus the async MediaCodec driver, with the simulator driving the real machine. | Unpredictable behaviour and polling overhead. | qa-smoke and export throughput, no regression |
| 4 | Catch-up and capacity planning from performance points. | Several 4K layers. | Two and three 4K60 layers: frames drawn per second per layer |

Risks: async MediaCodec has vendor quirks (Huawei, older Qualcomm), so phase 3 keeps the synchronous driver behind the same interface until the device matrix passes. The decoder ladder (`decoder_ladder.h`) and the software fallback stay as they are.
