package com.alforjadigital.ultimatevideoeditor.ui.screenshots

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.alforjadigital.ultimatevideoeditor.data.model.MediaAssetDto
import com.alforjadigital.ultimatevideoeditor.ui.editor.tray.AssetBody
import com.alforjadigital.ultimatevideoeditor.ui.editor.tray.AssetKind
import com.alforjadigital.ultimatevideoeditor.ui.editor.tray.TileSize
import com.alforjadigital.ultimatevideoeditor.ui.editor.tray.TrayDragController
import com.alforjadigital.ultimatevideoeditor.ui.editor.tray.TrayItem
import com.alforjadigital.ultimatevideoeditor.ui.editor.tray.TrayLayout
import com.alforjadigital.ultimatevideoeditor.ui.editor.tray.TrayState
import com.alforjadigital.ultimatevideoeditor.ui.theme.UVEditorTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The media tray's Media tab at half height on an ordinary phone upright (411 dp wide, a 256 dp body): one row of controls and
 * several rows of 16:9 tiles at every size, and the list. Goldens in `src/test/screenshots`; record with `-Puveditor.recordScreenshots`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-mdpi")
class MediaTrayScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val items = (1..14).map { i ->
        val asset = MediaAssetDto("a$i", "content://m/a$i", durationFrames = 300L * i, nativeFpsNum = 30, nativeFpsDen = 1, colorSpace = "Rec709-SDR")
        TrayItem(asset, AssetKind.VIDEO, "Clip_$i.mp4", usage = if (i % 4 == 0) 1 else 0, missing = false)
    }

    private fun shoot(name: String, state: TrayState) {
        compose.setContent {
            UVEditorTheme {
                Surface {
                    Box(Modifier.fillMaxWidth().height(256.dp)) {
                        AssetBody(state, {}, items, isImporting = false, onImport = {}, onAdd = {}, onAddMany = {}, drag = TrayDragController(), onPreview = null)
                    }
                }
            }
        }
        compose.onRoot().captureRoboImage("src/test/screenshots/$name.png")
    }

    @Test fun small() = shoot("tray_411dp_small", TrayState(tileSize = TileSize.SMALL))

    @Test fun medium() = shoot("tray_411dp_medium", TrayState(tileSize = TileSize.MEDIUM))

    @Test fun large() = shoot("tray_411dp_large", TrayState(tileSize = TileSize.LARGE))

    @Test fun list() = shoot("tray_411dp_list", TrayState(layout = TrayLayout.LIST))

    @Test fun searching() = shoot("tray_411dp_search", TrayState(query = "Clip_1", picking = true, picked = listOf("a1")))
}
