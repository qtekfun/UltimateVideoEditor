package com.alforjadigital.ultimatevideoeditor.proxy

import com.alforjadigital.ultimatevideoeditor.data.asIoFailure
import com.alforjadigital.ultimatevideoeditor.data.mediaOrNull
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer

/**
 * File access for making proxies, as raw descriptors so the generator stays free of Android types. Every
 * descriptor returned is detached: the caller owns it and must hand it to the engine or [close] it.
 */
interface ProxyMediaAccess {
    /** @throws IOException if the source cannot be read. */
    fun openSource(uri: String): Int

    /** Opens [file] for writing, created and truncated, seekable. @throws IOException on failure. */
    fun openOutput(file: File): Int

    fun close(fd: Int)

    /** Length of the source in bytes, or -1 when it is not known. */
    fun sizeOf(uri: String): Long

    /** @throws ProxyException with [ProxyErrorCode.SOURCE_UNREADABLE] if the file cannot be probed as video. */
    fun probe(uri: String): SourceInfo

    /**
     * Joins the finished pieces of a proxy into [out] without re-encoding: piece i starts at frame `pieces[i].first` of the
     * source, and each sample is written at the time a one-piece export would give it ([ProxyChunks.joinedUs]).
     * Returns false when the pieces cannot be joined as they are (their encoder set-up differs), so the caller makes the proxy
     * in one piece instead. @throws IOException when a file cannot be read or written.
     */
    fun join(pieces: List<Pair<Long, File>>, fpsNum: Int, fpsDen: Int, out: File): Boolean
}

class AndroidProxyMediaAccess(private val context: Context) : ProxyMediaAccess {
    override fun openSource(uri: String): Int {
        val descriptor = asIoFailure(uri) { context.contentResolver.openFileDescriptor(Uri.parse(uri), "r") }
        return (descriptor ?: throw FileNotFoundException(uri)).detachFd()
    }

    override fun openOutput(file: File): Int =
        ParcelFileDescriptor.open(
            file,
            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
        ).detachFd()

    override fun close(fd: Int) {
        try {
            ParcelFileDescriptor.adoptFd(fd).close()
        } catch (e: IOException) {
            // The descriptor is gone either way and there is nothing to retry.
        }
    }

    override fun sizeOf(uri: String): Long =
        mediaOrNull { context.contentResolver.openAssetFileDescriptor(Uri.parse(uri), "r")?.use { it.length } } ?: -1L

    override fun probe(uri: String): SourceInfo {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, Uri.parse(uri))
            fun number(key: Int) = retriever.extractMetadata(key)?.toLongOrNull()
            val width = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt()
            val height = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt()
            if (width == null || height == null || width <= 0 || height <= 0) {
                throw ProxyException(ProxyErrorCode.SOURCE_UNREADABLE, ProxyMessages.NO_VIDEO)
            }
            return SourceInfo(
                width = width,
                height = height,
                rotationDegrees = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0,
                bitrateBps = number(MediaMetadataRetriever.METADATA_KEY_BITRATE) ?: 0L,
                sizeBytes = sizeOf(uri),
            )
        } catch (e: RuntimeException) {
            throw ProxyException(ProxyErrorCode.SOURCE_UNREADABLE, "${ProxyMessages.UNREADABLE_PREFIX}${e.message}", e)
        } finally {
            retriever.release()
        }
    }

    override fun join(pieces: List<Pair<Long, File>>, fpsNum: Int, fpsDen: Int, out: File): Boolean {
        require(pieces.isNotEmpty()) { "nothing to join" }
        val formats = pieces.map { (_, file) -> withVideoTrack(file) { extractor, track -> extractor.getTrackFormat(track) } }
        val first = formats.first()
        if (formats.any { !sameSetup(first, it) }) return false
        out.delete()
        val muxer = try {
            MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } catch (e: IllegalArgumentException) {
            throw IOException("cannot write ${out.name}", e)
        }
        var started = false
        try {
            val track = muxer.addTrack(first)
            muxer.start()
            started = true
            val buffer = ByteBuffer.allocateDirect(first.maxInputSizeOr(JOIN_BUFFER_BYTES))
            val info = MediaCodec.BufferInfo()
            for ((startFrame, file) in pieces) {
                withVideoTrack(file) { extractor, source ->
                    extractor.selectTrack(source)
                    while (true) {
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) break
                        val flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                        info.set(0, size, ProxyChunks.joinedUs(startFrame, extractor.sampleTime, fpsNum, fpsDen), flags)
                        muxer.writeSampleData(track, buffer, info)
                        extractor.advance()
                    }
                }
            }
            started = false
            muxer.stop() // writes the index: the movie is complete only once this returns
            return true
        } catch (e: IllegalStateException) {
            out.delete()
            throw IOException("joining the proxy pieces failed", e)
        } catch (e: IllegalArgumentException) {
            out.delete()
            throw IOException("joining the proxy pieces failed", e)
        } finally {
            try {
                if (started) muxer.stop()
            } catch (e: IllegalStateException) {
                out.delete() // an unfinished movie is never kept
            } finally {
                muxer.release()
            }
        }
    }

    private fun <T> withVideoTrack(file: File, block: (MediaExtractor, Int) -> T): T {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: throw IOException("${file.name} has no video")
            return block(extractor, track)
        } finally {
            extractor.release()
        }
    }

    /** Pieces join only when a decoder set up for the first one decodes them all: same codec, size and parameter sets. */
    private fun sameSetup(a: MediaFormat, b: MediaFormat): Boolean =
        a.getString(MediaFormat.KEY_MIME) == b.getString(MediaFormat.KEY_MIME) &&
            a.getInteger(MediaFormat.KEY_WIDTH) == b.getInteger(MediaFormat.KEY_WIDTH) &&
            a.getInteger(MediaFormat.KEY_HEIGHT) == b.getInteger(MediaFormat.KEY_HEIGHT) &&
            CSD_KEYS.all { key -> a.bytesOf(key) contentEquals b.bytesOf(key) }

    private fun MediaFormat.bytesOf(key: String): ByteArray? {
        if (!containsKey(key)) return null
        val buffer = getByteBuffer(key)?.duplicate() ?: return null
        buffer.rewind()
        return ByteArray(buffer.remaining()).also { buffer.get(it) }
    }

    private fun MediaFormat.maxInputSizeOr(fallback: Int): Int =
        if (containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) maxOf(getInteger(MediaFormat.KEY_MAX_INPUT_SIZE), fallback) else fallback

    private companion object {
        val CSD_KEYS = listOf("csd-0", "csd-1", "csd-2")
        const val JOIN_BUFFER_BYTES = 4 * 1024 * 1024
    }
}
