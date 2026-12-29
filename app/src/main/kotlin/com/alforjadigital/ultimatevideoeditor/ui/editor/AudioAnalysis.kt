package com.alforjadigital.ultimatevideoeditor.ui.editor

import com.alforjadigital.ultimatevideoeditor.data.model.MediaAssetDto
import com.alforjadigital.ultimatevideoeditor.engine.audio.LoudnessResult
import java.io.File

/**
 * Offline measurements of a media file for the audio tools: integrated loudness (for "normalise")
 * and the noise profile of a quiet region (for noise suppression). Everything runs on the device
 * with classical signal processing; nothing leaves it. Implemented by [EditorAudio] on top of the
 * native engine, and by fakes in the tests.
 */
interface AudioAnalyzer {
    /**
     * Integrated loudness of [startMicros, endMicros) of [asset]'s sound.
     * @throws AudioAnalysisException with a message fit for the user when it cannot be measured.
     */
    suspend fun loudness(asset: MediaAssetDto, assetKey: Long, startMicros: Long, endMicros: Long): LoudnessResult

    /**
     * The 513-bin noise profile of [startMicros, endMicros) of [asset]'s sound.
     * @throws AudioAnalysisException when the region is too short or the media cannot be read.
     */
    suspend fun noiseProfile(asset: MediaAssetDto, assetKey: Long, startMicros: Long, endMicros: Long): FloatArray

    /** Stops a measurement in progress (it then fails with a [AudioAnalysisException]). */
    fun cancel()
}

/** A measurement that could not be done; [message] is meant for the user. */
class AudioAnalysisException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Loudness measurements kept per file and range, so normalising the same clip twice does not decode it again. */
interface LoudnessCache {
    fun get(key: String): Double?

    fun put(key: String, lufs: Double)

    companion object {
        /** A cache that remembers nothing. */
        val None: LoudnessCache = object : LoudnessCache {
            override fun get(key: String): Double? = null

            override fun put(key: String, lufs: Double) = Unit
        }

        /** Key of a measurement: the file, the source range and the file's length (a replaced file changes it). */
        fun keyOf(asset: MediaAssetDto, startFrame: Long, endFrame: Long): String =
            "${asset.id}:${asset.durationFrames}:$startFrame-$endFrame"
    }
}

/**
 * The loudness cache the app uses: one file under [filesDir] shared by every project (keys name the file and range, not
 * the project), so a measurement survives a restart and the same clip in another project is not measured again.
 */
fun loudnessCacheIn(filesDir: File): LoudnessCache = FileLoudnessCache(File(filesDir, LOUDNESS_CACHE_PATH))

internal const val LOUDNESS_CACHE_PATH = "loudness/cache.json"

/**
 * [LoudnessCache] on disk: one small JSON file of `key -> LUFS`, read once and rewritten on each new
 * measurement. A damaged or unreadable file is treated as empty (it only holds recomputable values).
 */
class FileLoudnessCache(file: File) : LoudnessCache {
    private val values = FileDoubleMap(file)

    override fun get(key: String): Double? = values.get(key)

    override fun put(key: String, lufs: Double) = values.put(key, lufs)
}
