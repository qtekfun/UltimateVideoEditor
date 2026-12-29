package com.alforjadigital.ultimatevideoeditor.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeEngineSmokeTest {
    @Test
    fun nativeLibraryLoadsAndReportsVersion() {
        val version = NativeEngineClient().version()
        assertTrue("unexpected version '$version'", version.isNotBlank())
    }
}
