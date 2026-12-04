package com.lumina.cleaner.domain.motion

import java.io.ByteArrayInputStream
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionPhotoParserTest {
    @Test
    fun recognizesGainMapsAndExplicitHdrFormats() {
        val positive = listOf(
            """hdrgm:Version="1.0" """,
            """xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/" """,
            """xmlns:other="http://ns.adobe.com/hdr-gain-map/1.0/" """,
            """Item:Semantic="GainMap" """,
            "HDRGainMapVersion", "HDRGainMapHeadroom", "HDR_GM",
            "Ultra HDR", "UltraHDR", "Pro XDR", "ProXDR", "HDR10", "HLG"
        )
        for (metadata in positive) {
            assertTrue(metadata, MotionPhotoParser.hasHdrHint(null, metadata))
        }
        for (metadata in listOf("HDR", "Auto HDR", "HDR Off", "Panasonic DMC-G7", "no_gainmapper", "Normal exposure")) {
            assertFalse(metadata, MotionPhotoParser.hasHdrHint(metadata))
        }
    }

    @Test
    fun recognitionDoesNotUseTheSystemLocale() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertTrue(MotionPhotoParser.hasHdrHint("HDRGAINMAPVERSION"))
            assertTrue(MotionPhotoParser.hasHdrHint("GAINMAP"))
            assertFalse(MotionPhotoParser.hasHdrHint("AUTO HDR"))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `skips motion tail scan for png gif webp bmp and allows jpeg heic`() {
        assertFalse(MotionPhotoParser.canContainMotionPhotoTail("screenshot_2026.png"))
        assertFalse(MotionPhotoParser.canContainMotionPhotoTail("BIG_GAME.PNG"))
        assertFalse(MotionPhotoParser.canContainMotionPhotoTail("meme.gif"))
        assertFalse(MotionPhotoParser.canContainMotionPhotoTail("sticker.webp"))
        assertFalse(MotionPhotoParser.canContainMotionPhotoTail("raw.bmp"))
        assertTrue(MotionPhotoParser.canContainMotionPhotoTail("IMG_20260101.jpg"))
        assertTrue(MotionPhotoParser.canContainMotionPhotoTail("IMG_20260101.HEIC"))
        assertTrue(MotionPhotoParser.canContainMotionPhotoTail(null))
    }

    @Test
    fun `chunked 64kb tail scanner finds ftyp straddling exact chunk boundary and reuses scratch`() {
        val totalSize = 200_000
        val payload = ByteArray(totalSize) { 0x11 }
        // Place box header (4 bytes) + "ftyp" right across the 64KB chunk boundary inside the tail scan
        val boundaryBoxOffset = MotionPhotoParser.TAIL_CHUNK_BYTES - 5
        writeVideoFileType(payload, boundaryBoxOffset)

        val scratch = MotionPhotoParser.allocateScratchBuffer()
        val found = MotionPhotoParser.findMp4FtypInTailStream(
            input = ByteArrayInputStream(payload),
            fileLength = totalSize.toLong(),
            scratchBuffer = scratch
        )
        assertNotNull(found)
        assertTrue(found!!.isMotionPhoto)
        assertEquals(boundaryBoxOffset.toLong(), found.videoOffset)
        assertEquals((totalSize - boundaryBoxOffset).toLong(), found.videoLength)

        // Reusing the same scratch buffer on a clean JPEG must not leak stale "ftyp" bytes
        val plainJpeg = ByteArray(180_000) { 0x22 }
        val notFound = MotionPhotoParser.findMp4FtypInTailStream(
            input = ByteArrayInputStream(plainJpeg),
            fileLength = plainJpeg.size.toLong(),
            scratchBuffer = scratch
        )
        assertNull(notFound)
    }

    @Test
    fun `tail scanner finds a six megabyte motion clip`() {
        val totalSize = 10_000_000
        val payload = ByteArray(totalSize) { 0x05 }
        val mp4Start = totalSize - 6_000_000
        writeVideoFileType(payload, mp4Start)

        val found = MotionPhotoParser.findMp4FtypInTailStream(
            input = ByteArrayInputStream(payload),
            fileLength = totalSize.toLong(),
            scratchBuffer = MotionPhotoParser.allocateScratchBuffer()
        )
        assertNotNull(found)
        assertEquals(mp4Start.toLong(), found!!.videoOffset)
        assertEquals(6_000_000L, found.videoLength)
    }
    @Test
    fun rejectsInvalidSizeAndNonVideoBrand() {
        val payload = ByteArray(20_000)
        writeVideoFileType(payload, 10_000, brand = "heic")
        writeVideoFileType(payload, 12_000, boxSize = 4)
        assertNull(MotionPhotoParser.findMp4FtypInTailStream(ByteArrayInputStream(payload), payload.size.toLong()))
    }

    @Test
    fun readsMotionLengthFromRdfDescription() {
        val xmp = """<rdf:Description Item:Semantic="MotionPhoto" Item:Length="1500000" />"""
        assertEquals(1_500_000L, MotionPhotoParser.extractMotionPhotoLength(xmp))
    }

    private fun writeVideoFileType(payload: ByteArray, offset: Int, brand: String = "isom", boxSize: Int = 24) {
        val box = java.nio.ByteBuffer.wrap(payload, offset, 16)
        box.putInt(boxSize)
        box.put("ftyp".encodeToByteArray())
        box.put(brand.encodeToByteArray())
        box.putInt(0)
    }
}
