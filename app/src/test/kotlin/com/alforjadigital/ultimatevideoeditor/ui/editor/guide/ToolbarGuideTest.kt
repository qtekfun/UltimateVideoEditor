package com.alforjadigital.ultimatevideoeditor.ui.editor.guide

import com.alforjadigital.ultimatevideoeditor.ui.about.AboutController
import com.alforjadigital.ultimatevideoeditor.ui.text.UiText
import com.alforjadigital.ultimatevideoeditor.ui.text.english
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Keeps the in-app toolbar guide from going stale: every editor icon needs a help entry, and every entry must
 * describe an icon that a screen really uses.
 */
class ToolbarGuideTest {
    private fun english(id: Int): String = UiText.res(id).english()

    private val sourceRoot: File =
        listOf(File("."), File("app")).map { File(it, "src/main/kotlin/com/alforjadigital/ultimatevideoeditor") }.first { it.isDirectory }

    /**
     * Icons that screens use but that are not editor symbols to explain, each with a reason. Check: the tick beside a toggle that is
     * on (loop playback) in an overflow menu, a state mark next to a documented tool, not a tool of its own.
     */
    private val notDocumented = setOf("Check")

    /** `EditorIcons.Foo` and `SelectionIcons.Foo` as written in the screens, except in the icon definitions and the guide itself. */
    private fun iconsUsedByScreens(): Set<String> {
        val reference = Regex("""\b(?:EditorIcons|SelectionIcons)\.([A-Z][A-Za-z]+)""")
        return sourceRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "EditorIcons.kt" && it.parentFile?.name != "guide" }
            .flatMap { file -> reference.findAll(file.readText()).map { it.groupValues[1] } }
            .toSet()
    }

    private fun iconsDocumented(): Set<String> = ToolbarGuide.entries.map { it.icon.name }.toSet()

    @Test
    fun `every icon the editor uses has a guide entry`() {
        val missing = iconsUsedByScreens() - iconsDocumented() - notDocumented
        assertTrue("Icons without a help entry in ToolbarGuide: $missing", missing.isEmpty())
    }

    @Test
    fun `every guide entry describes an icon some screen uses`() {
        val orphans = iconsDocumented() - iconsUsedByScreens()
        assertTrue("Guide entries for icons no screen uses: $orphans", orphans.isEmpty())
    }

    @Test
    fun `ids are unique and entries are complete`() {
        val ids = ToolbarGuide.entries.map { it.id } + ToolbarGuide.gestures.map { it.id }
        assertEquals("Duplicate ids: ${ids.groupBy { it }.filter { it.value.size > 1 }.keys}", ids.size, ids.toSet().size)
        for (entry in ToolbarGuide.entries) {
            assertTrue("${entry.id} needs a name and a help text", english(entry.nameRes).isNotBlank() && english(entry.helpRes).isNotBlank())
        }
        for (gesture in ToolbarGuide.gestures) {
            assertTrue("${gesture.id} needs a title and a help text", english(gesture.titleRes).isNotBlank() && english(gesture.helpRes).isNotBlank())
        }
    }

    @Test
    fun `no section is empty and an icon is documented once`() {
        for (section in GuideSection.entries) {
            assertTrue("Section ${section.name} has no entries", ToolbarGuide.entries.any { it.section == section })
        }
        assertEquals(ToolbarGuide.entries.size, ToolbarGuide.entries.map { it.icon.name }.toSet().size)
    }

    @Test
    fun `search matches names, help text and sections, and an empty query lists everything`() {
        assertEquals(ToolbarGuide.entries.size, ToolbarGuide.search("  ", ::english).size)
        assertTrue(ToolbarGuide.search("split", ::english).any { it.id == "split" })
        assertTrue(ToolbarGuide.search("SELECTION BAR", ::english).any { it.id == "copy" })
        assertTrue(ToolbarGuide.search("zzzz", ::english).isEmpty())
        assertTrue(ToolbarGuide.searchGestures("fullscreen", ::english).any { it.id == "double-tap-preview" })
    }

    @Test
    fun `the guide is reachable from the editor and from About, and the online guide is only handed to the browser`() {
        assertTrue(ToolbarGuide.entries.any { it.id == "help" })
        val editor = File(sourceRoot, "ui/editor/EditorDialogs.kt").readText()
        assertTrue(editor.contains("ToolbarGuideScreen"))
        val about = File(sourceRoot, "ui/about/AboutScreen.kt").readText()
        assertTrue(about.contains("ToolbarGuideScreen"))
        assertTrue(about.contains("Intent.ACTION_VIEW"))
        assertTrue(AboutController.ONLINE_GUIDE_URL.startsWith("https://"))
    }
}
