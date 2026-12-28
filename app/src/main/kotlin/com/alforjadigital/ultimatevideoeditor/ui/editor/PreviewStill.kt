package com.alforjadigital.ultimatevideoeditor.ui.editor

/** What the preview does with the composite under the playhead (see [previewStep]). */
internal enum class PreviewStep {
    /** Playing: the native clock follows the audio. */
    FOLLOW,

    /** Paused: draw the composite as a still frame; an empty one clears the picture to black. */
    SHOW,

    /** Playback has just stopped where nothing is under the playhead: keep its last frame up. */
    KEEP_LAST_FRAME,
}

/**
 * Paused with no clip under the playhead (a gap, or past the end after an undo shortened the project) the preview is black, as the
 * export and "save frame" give there. Keeping the last picture showed clips that were no longer at that place. Only the moment
 * playback stops at the end or in a gap keeps the last frame, so finishing playback does not flash to black.
 */
internal fun previewStep(isPlaying: Boolean, hasLayers: Boolean, wasFollowing: Boolean): PreviewStep = when {
    isPlaying -> PreviewStep.FOLLOW
    hasLayers -> PreviewStep.SHOW
    wasFollowing -> PreviewStep.KEEP_LAST_FRAME
    else -> PreviewStep.SHOW
}
