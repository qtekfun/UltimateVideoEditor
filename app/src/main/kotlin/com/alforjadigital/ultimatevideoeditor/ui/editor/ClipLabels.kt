package com.alforjadigital.ultimatevideoeditor.ui.editor

import com.alforjadigital.ultimatevideoeditor.ui.text.resolve
import com.alforjadigital.ultimatevideoeditor.ui.text.TextSource
import com.alforjadigital.ultimatevideoeditor.ui.text.UiText
import com.alforjadigital.ultimatevideoeditor.R
import com.alforjadigital.ultimatevideoeditor.domain.Clip
import com.alforjadigital.ultimatevideoeditor.domain.StillKind
import com.alforjadigital.ultimatevideoeditor.engine.still.StickerIds
import com.alforjadigital.ultimatevideoeditor.engine.timeline.SnapshotLabel
import java.text.BreakIterator
import java.util.Locale

/**
 * What the native timeline writes on a clip block: the name of a media clip, a title's text, a sticker's name. The canvas
 * draws it from bitmaps made with the system font, so any text works (accents, other scripts, symbols, emoji); it is
 * only tidied up: control characters and runs of blanks become one space, and it is cut, on a character boundary, to
 * [SnapshotLabel.MAX_CHARS] characters and [SnapshotLabel.MAX_BYTES] bytes of UTF-8.
 */
internal object ClipLabels {

    /** What [of] uses when it is not given the words of a language: only text that is data comes out, resource text is empty. */
    val RAW_ONLY: (UiText) -> String = { text ->
        text.resolve(object : TextSource {
            override fun string(id: Int, args: Array<Any>) = ""

            override fun plural(id: Int, quantity: Int, args: Array<Any>) = ""
        })
    }

    /**
     * The label for [clip], or null when its block needs none. [assetName] is the display name of the clip's media
     * (a file name); without one a media clip shows only its picture or waveform.
     */
    fun of(clip: Clip, assetName: String? = null, words: (UiText) -> String = RAW_ONLY): String? {
        clip.title?.let { title ->
            val text = clean(title.text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty())
            return text.ifEmpty { words(UiText.res(R.string.cl_text)) }.takeIf { it.isNotEmpty() }
        }
        if (clip.still == StillKind.STICKER) {
            val name = clip.assetId?.let { id -> (StickerIds.shapes + StickerIds.emoji).firstOrNull { it.id == id }?.let { words(it.labelText()) } }
            return clean(name.orEmpty()).ifEmpty { words(UiText.res(R.string.cl_sticker)) }.takeIf { it.isNotEmpty() }
        }
        return assetName?.let { clean(withoutExtension(it)) }?.takeIf { it.isNotEmpty() }
    }

    /** A file name without its extension (`.mp4`), when what follows the last dot looks like one. */
    fun withoutExtension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0 && name.length - dot - 1 in 1..5 && name.substring(dot + 1).all { it.isLetterOrDigit() }) name.substring(0, dot) else name
    }

    /** [text] as the canvas draws it: tidied and cut as described above, with an ellipsis where it was cut. */
    fun clean(text: String): String {
        val tidy = StringBuilder()
        var lastBlank = true
        for (ch in text) {
            val blank = ch.isWhitespace() || ch.isISOControl()
            when {
                blank -> if (!lastBlank) tidy.append(' ')
                else -> tidy.append(ch)
            }
            lastBlank = blank
        }
        val trimmed = tidy.toString().trimEnd()
        if (trimmed.isEmpty()) return ""
        val clusters = clustersOf(trimmed)
        if (fits(trimmed, clusters.size)) return trimmed
        // Cut at a cluster boundary and mark it, keeping the ellipsis inside the limits.
        var keep = minOf(clusters.size, SnapshotLabel.MAX_CHARS - 1)
        while (keep > 0 && !fits(clusters.take(keep).joinToString("") + ELLIPSIS, keep + 1)) keep--
        return (clusters.take(keep).joinToString("").trimEnd() + ELLIPSIS)
    }

    private fun fits(text: String, characters: Int) =
        characters <= SnapshotLabel.MAX_CHARS && SnapshotLabel.utf8Length(text) <= SnapshotLabel.MAX_BYTES

    /** The user-perceived characters of [text]: an emoji with a skin tone or a joined family stays whole. */
    private fun clustersOf(text: String): List<String> {
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        val out = ArrayList<String>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            out.add(text.substring(start, end))
            start = end
            end = iterator.next()
        }
        return out
    }

    private const val ELLIPSIS = "…"
}
