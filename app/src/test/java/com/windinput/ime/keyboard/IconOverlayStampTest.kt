package com.windinput.ime.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class IconOverlayStampTest {

    private val root: File = Files.createTempDirectory("icons").toFile()
    private val icons = File(root, "icons").apply { mkdirs() }
    private val dirs = listOf(icons)

    private fun svg(name: String, body: String = "<svg/>") = File(icons, "$name.svg").apply { writeText(body) }

    @Test
    fun unchangedDirGivesSameStamp() {
        svg("a")
        assertEquals(overlayStamp(dirs), overlayStamp(dirs))
    }

    @Test
    fun rewrittenIconChangesStamp() {
        val f = svg("a")
        val before = overlayStamp(dirs)
        f.writeText("<svg viewBox=\"0 0 24 24\"/>")
        f.setLastModified(f.lastModified() + 2000)
        assertNotEquals(before, overlayStamp(dirs))
    }

    @Test
    fun sameLengthNewerMtimeChangesStamp() {
        val f = svg("a", "<svg a/>")
        val before = overlayStamp(dirs)
        f.writeText("<svg b/>")
        f.setLastModified(f.lastModified() + 2000)
        assertNotEquals(before, overlayStamp(dirs))
    }

    @Test
    fun addedAndRemovedIconsChangeStamp() {
        svg("a")
        val one = overlayStamp(dirs)
        val b = svg("b")
        val two = overlayStamp(dirs)
        assertNotEquals(one, two)
        b.delete()
        assertEquals(one, overlayStamp(dirs))
    }

    @Test
    fun nonSvgFilesAreIgnored() {
        svg("a")
        val before = overlayStamp(dirs)
        File(icons, "README.md").writeText("x")
        File(icons, "a.svg.tmp").writeText("x")
        assertEquals(before, overlayStamp(dirs))
    }

    @Test
    fun missingDirIsEmptyAndCreatingItCountsAsChange() {
        val later = File(root, "later")
        val missing = overlayStamp(listOf(later))
        assertEquals(listOf(emptyList<IconFileStamp>()), missing)
        later.mkdirs()
        File(later, "x.svg").writeText("<svg/>")
        assertNotEquals(missing, overlayStamp(listOf(later)))
    }
}
