package com.alforjadigital.ultimatevideoeditor.ui.export

import com.alforjadigital.ultimatevideoeditor.data.interchange.BundleItemKind
import com.alforjadigital.ultimatevideoeditor.data.interchange.BundleVerification
import com.alforjadigital.ultimatevideoeditor.data.interchange.BundleWriteResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException
import com.alforjadigital.ultimatevideoeditor.ui.text.english
import com.alforjadigital.ultimatevideoeditor.ui.text.UiText

class BundleJobTextTest {
    private val gib = 1024L * 1024 * 1024
    private val mib = 1024L * 1024

    private val packing = BundleProgress(
        kind = BundleItemKind.MEDIA, itemName = "clip_a.mov", mediaIndex = 3, mediaCount = 12,
        doneBytes = (1.8 * gib).toLong(), totalBytes = (7.4 * gib).toLong(), bytesPerSecond = 42.0 * mib, remainingMs = 120_000,
    )

    @Test
    fun `byte sizes use one decimal in the right unit`() {
        assertEquals("7.4 GB", BundleJobText.bytes((7.4 * gib).toLong()))
        assertEquals("512.0 MB", BundleJobText.bytes(512 * mib))
        assertEquals("300 B", BundleJobText.bytes(300))
        assertEquals("1.0 KB", BundleJobText.bytes(1024))
    }

    @Test
    fun `done of total is in the unit of the total`() {
        assertEquals("1.8 of 7.4 GB", BundleJobText.bytesOf((1.8 * gib).toLong(), (7.4 * gib).toLong()).english())
        assertEquals("0.5 of 7.4 GB", BundleJobText.bytesOf(512 * mib, (7.4 * gib).toLong()).english())
        assertEquals("200.0 of 300.0 MB", BundleJobText.bytesOf(200 * mib, 300 * mib).english())
    }

    @Test
    fun `time left is rounded and worded`() {
        assertEquals("a few seconds left", BundleJobText.left(4_000).english())
        assertEquals("about 40 s left", BundleJobText.left(39_000).english())
        assertEquals("about 2 min left", BundleJobText.left(120_000).english())
        assertEquals("about 5 min left", BundleJobText.left(290_000).english())
        assertEquals("about 1 h 5 min left", BundleJobText.left((65 * 60_000).toLong()).english())
        assertEquals("about 2 h left", BundleJobText.left(2 * 3_600_000L).english())
    }

    @Test
    fun `the step line names the media file and its place`() {
        assertEquals("Packing media 3 of 12: clip_a.mov", BundleJobText.step(packing).english())
        assertEquals("Media 3 of 12", BundleJobText.shortStep(packing).english())
        assertEquals("Writing the project data", BundleJobText.step(BundleProgress()).english())
        assertEquals("Adding warm.cube", BundleJobText.step(BundleProgress(kind = BundleItemKind.RESOURCE, itemName = "warm.cube")).english())
    }

    @Test
    fun `the progress line is bytes then time left`() {
        assertEquals("1.8 of 7.4 GB, about 2 min left", BundleJobText.progressLine(packing).english())
        assertEquals("1.8 of 7.4 GB", BundleJobText.progressLine(packing.copy(remainingMs = null)).english())
    }

    @Test
    fun `the saved line has the size the count and how long it took`() {
        val result = BundleWriteResult(mediaCopied = 14, mediaSkipped = emptyList(), lutsIncluded = 2, fontsIncluded = 1)

        assertEquals(
            "Backup saved: Holiday.uvbundle (7.4 GB, 14 media files, 2 LUTs, 1 font, took 4:12)",
            BundleJobText.savedLine("Holiday.uvbundle", result, (7.4 * gib).toLong(), 252_000).english(),
        )
        assertEquals(
            "Backup saved: a.uvbundle (12.0 KB, 1 media file, took 3 s)",
            BundleJobText.savedLine("a.uvbundle", BundleWriteResult(1, emptyList()), 12 * 1024, 3_000).english(),
        )
    }

    @Test
    fun `what could not go in is listed`() {
        val result = BundleWriteResult(1, listOf("a.mov", "b.mov", "c.mov", "d.mov"), resourcesSkipped = listOf(UiText.Raw("Arial")))

        assertEquals("Not copied (cannot be read): a.mov, b.mov, c.mov and 1 more. Not included: Arial", BundleJobText.skippedLine(result).english())
        assertEquals("", BundleJobText.skippedLine(BundleWriteResult(1, emptyList())).english())
    }

    @Test
    fun `failures name their cause`() {
        assertTrue(BundleJobText.failure(IOException("write failed: ENOSPC (No space left on device)")).english().contains("storage is full"))
        assertTrue(BundleJobText.failure(com.alforjadigital.ultimatevideoeditor.data.ProjectError.Io("export bundle to content://x", IOException("No space left on device"))).english().contains("storage is full"))
        assertTrue(BundleJobText.failure(SecurityException("denied")).english().contains("permission"))
        assertTrue(BundleJobText.failure(FileNotFoundException("gone")).english().contains("could not be opened"))
        assertEquals(
            "Could not read clip.mov while writing the bundle (EIO)",
            BundleJobText.failure(IOException("could not read clip.mov while writing the bundle", IOException("EIO"))).english(),
        )
        assertEquals("IllegalStateException", BundleJobText.failure(IllegalStateException()).english())
    }

    private val running = BundleJobState.Running("p1", "Holiday", packing, 0)

    @Test
    fun `the running view feeds the bar the dialog and the notification the same words`() {
        val view = bundleViewFor(running)!!

        assertEquals("Backing up Holiday", view.title.english())
        assertEquals("Packing media 3 of 12: clip_a.mov", view.step.english())
        assertEquals("1.8 of 7.4 GB, about 2 min left", view.progressLine.english())
        assertEquals("42.0 MB/s", view.rateLine)
        assertEquals(24, view.percent)
        assertTrue(view.running)
        val note = bundleNotificationFor(running)!!
        assertEquals("Backing up Holiday", note.title.english())
        assertEquals("Media 3 of 12 · 1.8 of 7.4 GB, about 2 min left", note.text.english())
        assertEquals(24, note.progressPercent)
        assertTrue(note.ongoing && note.showCancel && note.bundle)
        assertNull(note.shareUri)
    }

    @Test
    fun `no bar position before the first byte`() {
        val note = bundleNotificationFor(running.copy(progress = BundleProgress()))!!

        assertTrue(note.indeterminate)
    }

    @Test
    fun `verifying shows an indeterminate check with Cancel`() {
        val note = bundleNotificationFor(running.copy(verifying = true))!!

        assertEquals("Checking the backup of Holiday", note.title.english())
        assertEquals("Checking the saved file", note.text.english())
        assertTrue(note.indeterminate && note.showCancel && note.ongoing)
    }

    private val result = BundleWriteResult(14, emptyList(), bytesWritten = (7.4 * gib).toLong())
    private val verified = BundleVerification.Verified(30, (7.4 * gib).toLong())

    @Test
    fun `a saved backup offers Share in the notification and the view`() {
        val done = BundleJobState.Done("p1", "Holiday", "content://out/h.uvbundle", "Holiday.uvbundle", result, verified, 252_000)

        val view = bundleViewFor(done)!!
        assertEquals("Backup saved", view.title.english())
        assertEquals("Backup saved: Holiday.uvbundle (7.4 GB, 14 media files, took 4:12)", view.message.english())
        assertTrue(view.detail.english(), view.detail.english().startsWith("Checked: the file is complete"))
        assertTrue(view.canShare)
        val note = bundleNotificationFor(done)!!
        assertEquals("Backup saved", note.title.english())
        assertEquals("Backup saved: Holiday.uvbundle (7.4 GB, 14 media files, took 4:12)", note.text.english())
        assertEquals("content://out/h.uvbundle", note.shareUri)
        assertFalse(note.ongoing || note.showCancel)
    }

    @Test
    fun `a warning leads with the problem and is not shareable`() {
        val done = BundleJobState.Done("p1", "Holiday", "content://out/h.uvbundle", "Holiday.uvbundle", result, BundleVerification.Warning(listOf(UiText.Raw("Its table of contents cannot be read"))), 1_000)

        val view = bundleViewFor(done)!!
        assertEquals("Backup saved, but check the file", view.title.english())
        assertTrue(view.detail.english(), view.detail.english().contains("table of contents"))
        assertFalse(view.canShare)
        assertTrue(bundleNotificationFor(done)!!.text.english().contains("table of contents"))
    }

    @Test
    fun `failed and cancelled with a leftover are shown, a clean cancel is not`() {
        val failed = BundleJobState.Failed("p1", "Holiday", UiText.Raw("The storage is full."), UiText.Raw("A partly written file could not be removed: x."))
        assertEquals("Backup failed", bundleViewFor(failed)?.title?.english())
        assertEquals("Backup failed", bundleNotificationFor(failed)?.title?.english())
        assertTrue(bundleViewFor(failed)!!.message.english().contains("could not be removed"))
        assertNull(bundleViewFor(BundleJobState.Cancelled("p1", "Holiday")))
        assertNull(bundleNotificationFor(BundleJobState.Cancelled("p1", "Holiday")))
        assertNull(bundleViewFor(BundleJobState.Idle))
        assertEquals("Backup cancelled", bundleViewFor(BundleJobState.Cancelled("p1", "Holiday", UiText.Raw("Left over.")))?.title?.english())
    }

    @Test
    fun `the suggested file name is safe`() {
        assertEquals("My_trip_2.uvbundle", suggestedBundleName("My trip 2"))
        assertEquals("project.uvbundle", suggestedBundleName("///"))
    }
}
