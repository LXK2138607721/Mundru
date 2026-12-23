package com.lumina.cleaner.ui.deck

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PaperCurlModelTest {

    private val density = 3.25f

    @Test
    fun `zero curl is strict identity for mesh and contour`() {
        val geom = measurePaper(1068, 1858, 9f / 16f, density)
        val out = FloatArray(2)
        PaperCurlModel.deformPaperLocal(geom.outerWidthPx.toFloat(), 0f, geom.outerWidthPx.toFloat(), geom.outerHeightPx.toFloat(), 0f, density, out, 0)
        assertEquals(geom.outerWidthPx.toFloat(), out[0], 0.0001f)
        assertEquals(0f, out[1], 0.0001f)

        val spec = PaperCurlModel.computeMeshSpec(geom.photo.width, geom.photo.height, 1016, 1806)
        val verts = FloatArray(spec.vertexCount * 2)
        val colors = IntArray(spec.vertexCount)
        PaperCurlModel.fillPaperMesh(geom, 1016, 1806, 0f, verts, colors, density, spec)
        for (c in colors) {
            assertEquals(0xFFFFFFFF.toInt(), c)
        }
        assertTrue(PaperCurlModel.hasConsistentTriangleWinding(verts, spec.meshW, spec.meshH))
    }

    @Test
    fun `right two corners lag right and curl inward symmetrically while left edge and right midpoint stay rigid`() {
        val w = 1068f
        val h = 1424f
        val a = 0.72f
        val tr = FloatArray(2)
        val br = FloatArray(2)
        val midRight = FloatArray(2)
        val tl = FloatArray(2)
        val bl = FloatArray(2)

        PaperCurlModel.deformPaperLocal(w, 0f, w, h, a, density, tr, 0)
        PaperCurlModel.deformPaperLocal(w, h, w, h, a, density, br, 0)
        PaperCurlModel.deformPaperLocal(w, h * 0.5f, w, h, a, density, midRight, 0)
        PaperCurlModel.deformPaperLocal(0f, 0f, w, h, a, density, tl, 0)
        PaperCurlModel.deformPaperLocal(0f, h, w, h, a, density, bl, 0)

        // Both right corners lag right (+dx) and pull inward symmetrically
        assertTrue(tr[0] > w && (tr[0] - w) <= PaperCurlModel.CURL_MAX_DX_DP * density + 0.01f)
        assertEquals(tr[0], br[0], 0.001f)
        assertTrue(tr[1] > 0f && tr[1] <= PaperCurlModel.CURL_MAX_DY_DP * density + 0.01f)
        assertEquals(tr[1], h - br[1], 0.001f)

        // Right midpoint and entire left edge remain rock solid
        assertEquals(w, midRight[0], 0.0001f)
        assertEquals(h * 0.5f, midRight[1], 0.0001f)
        assertEquals(0f, tl[0], 0.0001f)
        assertEquals(0f, tl[1], 0.0001f)
        assertEquals(0f, bl[0], 0.0001f)
        assertEquals(h, bl[1], 0.0001f)
    }

    @Test
    fun `triangles maintain consistent winding across normal and extreme aspect ratios at full curl`() {
        val ratios = listOf(9f / 32f, 9f / 17f, 9f / 16f, 3f / 4f, 1f, 4f / 3f, 16f / 9f, 17f / 9f, 32f / 9f)
        for (r in ratios) {
            val geom = measurePaper(1068, 1900, r, density)
            val srcW = if (r >= 1f) (1000f * r).toInt() else 1000
            val srcH = if (r >= 1f) 1000 else (1000f / r).toInt()
            val spec = PaperCurlModel.computeMeshSpec(geom.photo.width, geom.photo.height, srcW, srcH)
            assertTrue("meshW in 10..32: ${spec.meshW}", spec.meshW in 10..32)
            assertTrue("meshH in 10..32: ${spec.meshH}", spec.meshH in 10..32)

            val verts = FloatArray(spec.vertexCount * 2)
            val colors = IntArray(spec.vertexCount)
            for (amt in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
                PaperCurlModel.fillPaperMesh(geom, srcW, srcH, amt, verts, colors, density, spec)
                for (v in verts) assertTrue(v.isFinite())
                assertTrue(
                    "Winding flipped for ratio=$r amt=$amt spec=$spec",
                    PaperCurlModel.hasConsistentTriangleWinding(verts, spec.meshW, spec.meshH)
                )
            }
        }
    }

    @Test
    fun `extreme crop refines only the cropped axis up to 32 divisions`() {
        val geom = measurePaper(1068, 1900, 32f / 9f, density)
        val spec = PaperCurlModel.computeMeshSpec(geom.photo.width, geom.photo.height, 3200, 900)
        assertTrue("Expected horizontal refinement for 32:9 cropped to 16:9: ${spec.meshW}", spec.meshW in 18..32)
        assertEquals(PaperCurlModel.BASE_MESH_DIVISIONS, spec.meshH)
    }

    @Test
    fun `dragCurl and exitCurl stay continuous across release handoff and return zero on cancel`() {
        assertEquals(0f, PaperCurlModel.dragDirectionWeight(100f, 0f), 0.0001f)
        assertEquals(0f, PaperCurlModel.dragDirectionWeight(-10f, 20f), 0.0001f)
        assertTrue(PaperCurlModel.dragDirectionWeight(-120f, 0f) == 1f)
        assertEquals(0f, PaperCurlModel.dragDirectionWeight(-120f, 0f, verticalTrashPull = 0.5f), 0.0001f)

        val a0 = PaperCurlModel.dragCurl(300f, 1000f, 1f)
        assertTrue("Expected positive drag curl: $a0", a0 in 0.2f..0.72f)
        assertEquals(0f, PaperCurlModel.dragCurl(0f, 1000f, 1f), 0.0001f)

        val release = PaperCurlReleaseState(
            startAmount = a0,
            startX = -300f,
            startY = 0f,
            startRotationZ = -10.5f,
            targetX = -1300f,
            vx = -900f * density,
            vy = 0f,
            density = density
        )
        // Exact continuity at release point (u=0)
        assertEquals(a0, PaperCurlModel.exitCurlAtX(-300f, release), 0.0001f)
        val mid = PaperCurlModel.exitCurlAtX(-700f, release)
        assertTrue("Exit curl should peak above start: $mid > $a0", mid > a0)
        val end = PaperCurlModel.exitCurlAtX(-1300f, release)
        assertTrue("Exit curl tapers gently at tail: $end < $mid && $end > 0.5f", end < mid && end > 0.5f)
        // Progress never resets when mid-flight handoff continues from -800px
        assertEquals(0.5f, PaperCurlModel.exitProgress(-800f, release), 0.001f)
    }

    @Test
    fun `roundRect contour points match single-point deformation at exact corners`() {
        val geom = PaperGeometry(
            outer = Rect(0f, 0f, 1000f, 1000f),
            photo = Rect(26f, 26f, 974f, 974f),
            outerRadiusPx = 78f,
            innerRadiusPx = 52f,
            insetPx = 26
        )
        val pts = FloatArray(256)
        val count = PaperCurlModel.fillDeformedRoundRectPoints(
            left = 0f, top = 0f, right = 1000f, bottom = 1000f,
            radius = 0f, outerW = 1000f, outerH = 1000f,
            amount = 0.8f, density = 3f, outPoints = pts
        )
        assertTrue(count > 40)
        val expectedTR = FloatArray(2)
        PaperCurlModel.deformPaperLocal(1000f, 0f, 1000f, 1000f, 0.8f, 3f, expectedTR, 0)
        var minDist = Float.MAX_VALUE
        for (i in 0 until count) {
            val dx = pts[i * 2] - expectedTR[0]
            val dy = pts[i * 2 + 1] - expectedTR[1]
            val d = kotlin.math.sqrt(dx * dx + dy * dy)
            if (d < minDist) minDist = d
        }
        assertTrue("Expected contour to hit exact deformed top-right corner, minDist=$minDist", minDist < 0.01f)
        assertTrue(geom.insetPx == 26)
        assertTrue(abs(pts[0] - 0f) < 0.01f)
    }
}
