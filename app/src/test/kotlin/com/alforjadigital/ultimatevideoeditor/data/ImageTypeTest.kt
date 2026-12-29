package com.alforjadigital.ultimatevideoeditor.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A photo whose source gives no media type (a file:// path, some providers) was probed as a video, failed and was shown as a
 * missing file (reference phone, the QA photos project). Without a type the name decides.
 */
class ImageTypeTest {
    @Test
    fun `no type or the generic binary type counts as untyped`() {
        assertTrue(isUntyped(null))
        assertTrue(isUntyped("application/octet-stream"))
        assertFalse(isUntyped("video/mp4"))
        assertFalse(isUntyped("image/png"))
    }

    @Test
    fun `picture names are recognised whatever their case`() {
        for (name in listOf("photo.png", "IMG_0001.JPG", "shot.jpeg", "a.b.webp", "pic.HEIC", "x.avif", "anim.gif")) assertTrue(name, hasImageName(name))
        for (name in listOf("clip.mp4", "movie.mov", "png", "photo", null, "song.m4a")) assertFalse("$name", hasImageName(name))
    }
}
