#pragma once

namespace uv::render {

// What the preview shows when no clip is under the playhead (a gap, or past the end of the project).
//  - Still (paused, scrubbing, editing: setScene): black, as the export and "save frame" give there. Keeping the last picture
//    showed clips that were no longer at that place, for instance after an undo shortened the project.
//  - Playing (playScene): the last frame stays up while the clock is paused over the gap (SPECS 5.3), so playback does not flash.
enum class EmptySceneAction { KeepLastFrame, Clear };

constexpr EmptySceneAction emptySceneAction(bool playing) {
    return playing ? EmptySceneAction::KeepLastFrame : EmptySceneAction::Clear;
}

}  // namespace uv::render
