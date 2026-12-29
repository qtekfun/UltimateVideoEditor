package com.alforjadigital.ultimatevideoeditor.proxy

import com.alforjadigital.ultimatevideoeditor.ui.text.UiText
import com.alforjadigital.ultimatevideoeditor.R
import com.alforjadigital.ultimatevideoeditor.data.model.MediaAssetDto
import com.alforjadigital.ultimatevideoeditor.domain.SourceColorSpace
import kotlinx.serialization.Serializable
import java.security.MessageDigest

/** Where a proxy of one source file stands. Only [READY] proxies are ever used. */
enum class ProxyState { QUEUED, RUNNING, READY, STALE, FAILED }

/**
 * Everything needed to (re)generate the proxy of one source file. It is kept in the index so a process that
 * restarts can resume the queue without the project that asked for the proxy being open.
 */
@Serializable
data class ProxyJob(
    val uri: String,
    val durationFrames: Long,
    val fpsNum: Int,
    val fpsDen: Int,
    val colorSpace: String,
)

/** One proxy in the side index. The project file never mentions proxies. */
@Serializable
data class ProxyEntry(
    val key: String,
    val job: ProxyJob,
    val state: ProxyState,
    /** The short side the proxy was asked for (720 or 1080); part of [key], so changing it makes new proxies. */
    val targetShortSide: Int,
    val width: Int = 0,
    val height: Int = 0,
    /** The finished file inside the proxy directory; null until [ProxyState.READY]. */
    val fileName: String? = null,
    val bytes: Long = 0,
    /** Size of the source when the proxy was made, to notice a source that changed under the same address. */
    val sourceBytes: Long = 0,
    val createdAtMs: Long = 0,
    val lastUsedMs: Long = 0,
    val error: String? = null,
    /**
     * The colour space of the proxy FILE (`SourceColorSpace` id): an HDR source gets an HLG proxy where the device can encode one,
     * else an SDR stand-in. Old entries without the field are SDR proxies, which they were.
     */
    val colorSpace: String = SourceColorSpace.SDR.id,
)

object ProxyKeys {
    /**
     * Same file, same length and frame rate, same proxy size: same key. A relinked asset gets a new key. An HDR source's colour space is
     * part of the key, so the SDR stand-ins that older versions made for HDR files are not mistaken for the HDR proxies made now;
     * SDR sources keep their keys (and their proxies).
     */
    fun of(job: ProxyJob, targetShortSide: Int): String {
        val colour = if (SourceColorSpace.fromId(job.colorSpace) == SourceColorSpace.SDR) "" else "|${job.colorSpace}"
        val text = "${job.uri}|${job.durationFrames}|${job.fpsNum}/${job.fpsDen}|$targetShortSide$colour"
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        return digest.take(KEY_BYTES).joinToString("") { "%02x".format(it) }
    }

    private const val KEY_BYTES = 8
}

fun jobOf(asset: MediaAssetDto): ProxyJob =
    ProxyJob(asset.uri, asset.durationFrames, asset.nativeFpsNum, asset.nativeFpsDen, asset.colorSpace)

/** Whether an asset is the kind of media a proxy can stand in for: decoded video, not a photo or audio. */
fun MediaAssetDto.canHaveProxy(): Boolean = hasVideo && !isImage

enum class ProxyErrorCode {
    /** The source is already small enough: a proxy would not help. */
    NOT_NEEDED,
    SOURCE_UNREADABLE,
    ENCODER_UNSUPPORTED,
    CANCELLED,
    IO,
    ENGINE,
}

/** A proxy could not be made. Never swallowed: the code decides what the user is told. */
class ProxyException(val code: ProxyErrorCode, message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The diagnostics a proxy job stores in its index entry (English, they live on disk) and the words for them: [describe] turns a stored text
 * into resource text; anything else (a message from the encoder) is shown as it is.
 */
object ProxyMessages {
    const val FAILED = "The proxy failed" // i18n-ok: stored diagnostic, worded by describe
    const val NOT_FINISHED = "The proxy file could not be finished" // i18n-ok: stored diagnostic, worded by describe
    const val OPEN_PREFIX = "Cannot open a file for the proxy: " // i18n-ok: stored diagnostic, worded by describe
    const val NOT_MADE = "The proxy could not be made" // i18n-ok: stored diagnostic, worded by describe
    const val CANCELLED = "The proxy was cancelled" // i18n-ok: internal outcome, never shown (a cancelled job leaves no entry)
    const val NOT_OPENED = "The proxy could not be opened" // i18n-ok: stored diagnostic, worded by describe
    const val SOURCE_CHANGED = "The source file changed" // i18n-ok: stored diagnostic, worded by describe
    const val NO_VIDEO = "The file has no video picture to make a proxy of" // i18n-ok: stored diagnostic, worded by describe
    const val UNREADABLE_PREFIX = "The source cannot be read: " // i18n-ok: stored diagnostic, worded by describe

    fun describe(stored: String): UiText = when {
        stored == FAILED -> UiText.res(R.string.px_failed)
        stored == NOT_FINISHED -> UiText.res(R.string.px_not_finished)
        stored.startsWith(OPEN_PREFIX) -> UiText.res(R.string.px_open, stored.removePrefix(OPEN_PREFIX))
        stored == NOT_MADE -> UiText.res(R.string.px_not_made)
        stored == NOT_OPENED -> UiText.res(R.string.px_not_opened)
        stored == SOURCE_CHANGED -> UiText.res(R.string.px_source_changed)
        stored == NO_VIDEO -> UiText.res(R.string.px_no_video)
        stored.startsWith(UNREADABLE_PREFIX) -> UiText.res(R.string.px_unreadable, stored.removePrefix(UNREADABLE_PREFIX))
        else -> UiText.Raw(stored)
    }
}
