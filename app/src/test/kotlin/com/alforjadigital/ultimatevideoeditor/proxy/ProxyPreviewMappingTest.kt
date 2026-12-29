package com.alforjadigital.ultimatevideoeditor.proxy

import com.alforjadigital.ultimatevideoeditor.domain.FrameIndex
import com.alforjadigital.ultimatevideoeditor.domain.FrameRate
import com.alforjadigital.ultimatevideoeditor.domain.TimelineOps
import com.alforjadigital.ultimatevideoeditor.domain.clip
import com.alforjadigital.ultimatevideoeditor.domain.getOrFail
import com.alforjadigital.ultimatevideoeditor.domain.timeline
import com.alforjadigital.ultimatevideoeditor.domain.track
import com.alforjadigital.ultimatevideoeditor.ui.editor.previewRequestsAt
import com.alforjadigital.ultimatevideoeditor.ui.editor.previewRequestsWithSources
import com.alforjadigital.ultimatevideoeditor.ui.export.buildExportPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A proxy is the same movie at the same frame rate and length, so mapping a timeline frame to a source
 * frame must not change with it; only the file, and the colour reading, do.
 */
class ProxyPreviewMappingTest {
    private val fps = FrameRate(30, 1)
    private val asset = testAsset(id = "a1", uri = "content://original", frames = 600, colorSpace = "Rec2020-HLG")
    private val proxyUri = "file:///cache/proxies/k.mp4"
    private val toProxy: (com.alforjadigital.ultimatevideoeditor.data.model.MediaAssetDto) -> ResolvedSource =
        { ResolvedSource(proxyUri, proxyAssetId = it.id, originalUri = it.uri) }

    private fun at(frame: Long, sourceOf: (com.alforjadigital.ultimatevideoeditor.data.model.MediaAssetDto) -> ResolvedSource) =
        previewRequestsWithSources(
            timeline(track("v1", clip("c", 10, 300, srcIn = 40, asset = "a1"))),
            listOf(asset), fps, FrameIndex(frame), sourceOf,
        ) { 1 }.single()

    @Test
    fun `the proxy changes the file and the colour reading, not a single frame number`() {
        for (frame in listOf(10L, 11L, 100L, 309L)) {
            val original = at(frame) { ResolvedSource(it.uri) }
            val proxied = at(frame, toProxy)

            assertEquals(original.sourceFrame, proxied.sourceFrame)
            assertEquals(original.endFrame, proxied.endFrame)
            assertEquals(original.assetKey, proxied.assetKey)
            assertEquals(original.reverse, proxied.reverse)
            assertEquals(original.transform, proxied.transform)
        }
        val original = at(100) { ResolvedSource(it.uri) }
        val proxied = at(100, toProxy)
        assertEquals("content://original", original.uri)
        assertNull(original.proxyAssetId)
        assertEquals(proxyUri, proxied.uri)
        assertEquals("a1", proxied.proxyAssetId)
    }

    @Test
    fun `a proxy is read as SDR whatever the original was`() {
        assertEquals(-1, at(100) { ResolvedSource(it.uri) }.sourceOverride) // the file's own (HLG)
        assertEquals(0, at(100, toProxy).sourceOverride) // the proxy is Rec.709
    }

    @Test
    fun `retimed clips map the same frames through a proxy`() {
        val fast = TimelineOps.setSpeed(timeline(track("v1", clip("c", 0, 200, asset = "a1"))), "c", 2, 1).getOrFail()
        fun frameAt(frame: Long, sourceOf: (com.alforjadigital.ultimatevideoeditor.data.model.MediaAssetDto) -> ResolvedSource) =
            previewRequestsWithSources(fast, listOf(asset), fps, FrameIndex(frame), sourceOf) { 1 }.single().sourceFrame

        for (frame in listOf(0L, 7L, 50L, 99L)) {
            assertEquals(frameAt(frame) { ResolvedSource(it.uri) }, frameAt(frame, toProxy))
        }
    }

    @Test
    fun `the plain preview mapping still uses the original`() {
        val request = previewRequestsAt(
            timeline(track("v1", clip("c", 0, 100, asset = "a1"))),
            listOf(asset), fps, FrameIndex(5),
        ) { 1 }.single()

        assertEquals("content://original", request.uri)
        assertNull(request.proxyAssetId)
    }

    @Test
    fun `export code never reaches the proxy package`() {
        val appDir = listOf(File("."), File("app")).first { File(it, "src/main/AndroidManifest.xml").exists() }
        val exportSources = listOf("src/main/kotlin/com/alforjadigital/ultimatevideoeditor/ui/export", "src/main/kotlin/com/alforjadigital/ultimatevideoeditor/engine/export")
            .flatMap { File(appDir, it).walkTopDown().filter { f -> f.isFile && f.extension == "kt" }.toList() }
        assertTrue("export sources not found", exportSources.isNotEmpty())

        val offenders = exportSources.filter { file ->
            val text = file.readText()
            text.contains("uveditor.proxy") || text.contains("ProxyManager") || text.contains("MediaPurpose") || text.contains("ResolvedSource")
        }.map { it.name }

        assertTrue("Export must always read the originals; these files mention proxies: $offenders", offenders.isEmpty())
    }

    @Test
    fun `the export plan refers to assets by id and carries the same frames with or without proxies`() {
        val tl = timeline(track("v1", clip("c", 10, 300, srcIn = 40, asset = "a1")))

        val plan = buildExportPlan(tl, listOf(asset), fps)!!

        // The exporter opens each asset by its own uri (MediaAssetDto.uri); the plan has no uri to swap.
        assertEquals(setOf("a1"), plan.assetKeys.keys)
        val clip = plan.videoClips.single()
        assertEquals(10L, clip.startFrame)
        assertEquals(40L, clip.sourceInFrame)
        assertEquals(1, clip.colorMode) // the original's own HLG reading, not the proxy's SDR
    }

    @Test
    fun `an HDR proxy is read as HLG and an SDR stand-in as SDR`() {
        val hdrProxy: (com.alforjadigital.ultimatevideoeditor.data.model.MediaAssetDto) -> ResolvedSource =
            { ResolvedSource(proxyUri, proxyAssetId = it.id, originalUri = it.uri, proxyColorSpace = "Rec2020-HLG") }
        assertEquals(1, at(100, hdrProxy).sourceOverride)
        assertEquals(0, at(100, toProxy).sourceOverride)
    }

    @Test
    fun `the preview note says when a proxy is on screen and when its colours differ from the original`() {
        val hdrProxy: (com.alforjadigital.ultimatevideoeditor.data.model.MediaAssetDto) -> ResolvedSource =
            { ResolvedSource(proxyUri, proxyAssetId = it.id, originalUri = it.uri, proxyColorSpace = "Rec2020-HLG") }
        val sdrAsset = testAsset(id = "a1", uri = "content://original", frames = 600)
        fun note(sourceOf: (com.alforjadigital.ultimatevideoeditor.data.model.MediaAssetDto) -> ResolvedSource, assetOf: com.alforjadigital.ultimatevideoeditor.data.model.MediaAssetDto) =
            com.alforjadigital.ultimatevideoeditor.ui.editor.previewProxyNote(
                previewRequestsWithSources(timeline(track("v1", clip("c", 10, 300, srcIn = 40, asset = "a1"))), listOf(assetOf), fps, FrameIndex(100), sourceOf) { 1 },
                listOf(assetOf),
            )

        assertEquals(com.alforjadigital.ultimatevideoeditor.ui.editor.PreviewProxyNote.NONE, note({ ResolvedSource(it.uri) }, asset))
        assertEquals(com.alforjadigital.ultimatevideoeditor.ui.editor.PreviewProxyNote.PROXY, note(hdrProxy, asset)) // an HDR proxy keeps the colours
        assertEquals(com.alforjadigital.ultimatevideoeditor.ui.editor.PreviewProxyNote.PROXY_SDR_OF_HDR, note(toProxy, asset)) // SDR stand-in of an HLG file
        assertEquals(com.alforjadigital.ultimatevideoeditor.ui.editor.PreviewProxyNote.PROXY, note(toProxy, sdrAsset)) // SDR of SDR: nothing differs
    }
}
