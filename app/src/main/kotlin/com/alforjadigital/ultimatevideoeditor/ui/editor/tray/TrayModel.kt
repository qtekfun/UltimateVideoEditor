package com.alforjadigital.ultimatevideoeditor.ui.editor.tray

import com.alforjadigital.ultimatevideoeditor.R
import androidx.annotation.StringRes
import com.alforjadigital.ultimatevideoeditor.data.MissingMedia
import com.alforjadigital.ultimatevideoeditor.data.model.MediaAssetDto
import com.alforjadigital.ultimatevideoeditor.domain.Timeline

/** Tabs of the media tray. Only [MEDIA] and [AUDIO] list project assets; [FOLDERS] browses the folders the user linked. */
enum class TrayTab(@StringRes val labelRes: Int) {
    MEDIA(R.string.ed_s3_tray_media),
    STICKERS(R.string.ed_s3_tray_stickers),
    TEMPLATES(R.string.ed_s3_tray_titles),
    AUDIO(R.string.ed_s3_tray_audio),
    FOLDERS(R.string.ed_fl_tab),
}

/** What the media tab shows. [UNUSED] lists assets that no clip on the timeline refers to. */
enum class AssetFilter(@StringRes val labelRes: Int) {
    ALL(R.string.ed_s3_filter_all),
    VIDEO(R.string.ed_s3_filter_video),
    PHOTO(R.string.ed_s3_filter_photos),
    UNUSED(R.string.ed_s3_filter_unused),
}

enum class TrayLayout { GRID, LIST }

/**
 * How big a grid tile is: the narrowest width a tile may have at font scale 1 (the grid fits as many columns as it can). Tiles are 16:9,
 * the shape of most footage, so a short bottom tray shows several rows. [SMALL] hides the name on the tile (the list view and the
 * preview show it). A pinch on the grid steps through them ([afterPinch]).
 */
enum class TileSize(val minWidthDp: Float) {
    SMALL(72f),
    MEDIUM(104f),
    LARGE(152f),
    ;

    fun larger(): TileSize = entries[(ordinal + 1).coerceAtMost(entries.lastIndex)]

    fun smaller(): TileSize = entries[(ordinal - 1).coerceAtLeast(0)]

    /** The size after fingers spread ([zoom] > 1) or close by [zoom] since the last step; null while the change is still too small. */
    fun afterPinch(zoom: Float): TileSize? = when {
        zoom >= PINCH_STEP -> larger()
        zoom <= 1f / PINCH_STEP -> smaller()
        else -> null
    }

    companion object {
        /** How far the fingers move apart (or together) for one size step. */
        const val PINCH_STEP = 1.3f

        /** A stored name back to a size; anything unknown is the default. */
        fun parse(name: String?): TileSize = entries.firstOrNull { it.name == name } ?: MEDIUM
    }
}

/** The snap heights of the tray when it is a bottom panel. */
enum class TrayHeight {
    COLLAPSED,
    HALF,
    FULL,
    ;

    fun taller(): TrayHeight = entries[(ordinal + 1).coerceAtMost(entries.lastIndex)]

    fun shorter(): TrayHeight = entries[(ordinal - 1).coerceAtLeast(0)]
}

/** Everything the tray remembers about how it is shown. Pure data: the editor state holds the assets. */
data class TrayState(
    val tab: TrayTab = TrayTab.MEDIA,
    val filter: AssetFilter = AssetFilter.ALL,
    val query: String = "",
    val layout: TrayLayout = TrayLayout.GRID,
    val tileSize: TileSize = TileSize.MEDIUM,
    val height: TrayHeight = TrayHeight.COLLAPSED,
    /** The tray is choosing several assets to add together: a tap numbers a tile instead of adding it. */
    val picking: Boolean = false,
    /** The chosen asset ids in the order they were chosen (the numbers on the tiles). */
    val picked: List<String> = emptyList(),
) {
    /** Turns choosing on or off; leaving it forgets the choice. */
    fun withPicking(on: Boolean): TrayState = copy(picking = on, picked = if (on) picked else emptyList())

    /** A tap on [assetId] while choosing: chosen assets lose their place (the later ones renumber down), others go last. */
    fun togglePicked(assetId: String): TrayState =
        copy(picked = if (assetId in picked) picked - assetId else picked + assetId)

    /** The number shown on a tile (1 for the first chosen), or 0 when it is not chosen. */
    fun pickNumber(assetId: String): Int = picked.indexOf(assetId) + 1

    /** What the tray shows after the choice was added: choosing is over. */
    fun afterAdding(): TrayState = withPicking(false)


    /** Selects [tab] and makes sure a bottom tray is tall enough to show it. */
    fun open(tab: TrayTab): TrayState = copy(tab = tab, height = if (height == TrayHeight.COLLAPSED) TrayHeight.HALF else height)
}

enum class AssetKind { VIDEO, PHOTO, AUDIO }

val MediaAssetDto.kind: AssetKind
    get() = when {
        isImage -> AssetKind.PHOTO
        hasVideo -> AssetKind.VIDEO
        else -> AssetKind.AUDIO
    }

/** One asset as the tray lists it. */
data class TrayItem(
    val asset: MediaAssetDto,
    val kind: AssetKind,
    val name: String,
    /** How many clips on the timeline use the asset. */
    val usage: Int,
    val missing: Boolean,
)

/** Number of timeline clips per asset id. */
fun usageCounts(timeline: Timeline): Map<String, Int> {
    val counts = HashMap<String, Int>()
    for (track in timeline.tracks) for (clip in track.clips) {
        val id = clip.assetId ?: continue
        counts[id] = (counts[id] ?: 0) + 1
    }
    return counts
}

/**
 * The assets the tray lists for [tab], in library order (which is the order the user arranged them in),
 * narrowed by [filter] and a case-insensitive [query] on the file name. The audio tab ignores the filter
 * but not the query; tabs without assets list nothing.
 */
fun trayItems(
    assets: List<MediaAssetDto>,
    usage: Map<String, Int>,
    missing: Set<String>,
    tab: TrayTab,
    filter: AssetFilter,
    query: String,
): List<TrayItem> {
    if (tab != TrayTab.MEDIA && tab != TrayTab.AUDIO) return emptyList()
    val needle = query.trim()
    return assets.asSequence()
        .filter { asset ->
            val kind = asset.kind
            when (tab) {
                TrayTab.AUDIO -> kind == AssetKind.AUDIO
                else -> kind != AssetKind.AUDIO && when (filter) {
                    AssetFilter.ALL -> true
                    AssetFilter.VIDEO -> kind == AssetKind.VIDEO
                    AssetFilter.PHOTO -> kind == AssetKind.PHOTO
                    AssetFilter.UNUSED -> (usage[asset.id] ?: 0) == 0
                }
            }
        }
        .map { TrayItem(it, it.kind, MissingMedia.nameOf(it), usage[it.id] ?: 0, it.id in missing) }
        .filter { needle.isEmpty() || it.name.contains(needle, ignoreCase = true) }
        .toList()
}

/**
 * Moves asset [assetId] so it ends up at index [toIndex] of the library (clamped), keeping the others in
 * order. An unknown id, or a move that changes nothing, returns the same list.
 */
fun moveAsset(assets: List<MediaAssetDto>, assetId: String, toIndex: Int): List<MediaAssetDto> {
    val from = assets.indexOfFirst { it.id == assetId }
    if (from < 0) return assets
    val target = toIndex.coerceIn(0, assets.lastIndex)
    if (target == from) return assets
    val result = assets.toMutableList()
    result.add(target, result.removeAt(from))
    return result
}

/** "HLG" or "PQ" for HDR media, null for ordinary SDR files (no badge is shown for those). */
fun colourBadge(asset: MediaAssetDto): String? = when {
    asset.colorSpace.contains("HLG", ignoreCase = true) -> "HLG"
    asset.colorSpace.contains("PQ", ignoreCase = true) || asset.colorSpace.contains("2084") -> "PQ"
    else -> null
}
