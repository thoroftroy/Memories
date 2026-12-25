package dev.wonderdesk.cinema

import org.junit.Assert.*
import org.junit.Test

class MovieModelTest {
    private val m = Movie(listOf(Clip(1, 0, 0, 10_000), Clip(2, 1, 1_000, 5_000, speed = 2f)))

    @Test fun timeOfTheMovieAndOfItsVideos() {
        assertEquals(12_000, m.total); assertEquals(0, m.indexAt(9_999)); assertEquals(1, m.indexAt(10_000)); assertEquals(1, m.indexAt(12_000))
        assertEquals(3_000, m.sourceTime(1, 11_000)); assertEquals(5_000, m.sourceTime(1, 99_000))
    }
    @Test fun splitKeepsEveryMomentOnce() {
        val s = m.split(11_000)!!
        assertEquals(listOf(0L to 10_000L, 1_000L to 3_000L, 3_000L to 5_000L), s.clips.map { it.start to it.end }); assertEquals(m.total, s.total)
        assertEquals(3, s.clips.map { it.id }.toSet().size); assertNull(m.split(50))
    }
    @Test fun trimStaysInsideTheVideo() {
        assertEquals(0L to 10_000L, m.trim(0, -500, 10_000, 10_000).clips[0].let { it.start to it.end })
        assertEquals(9_800L, m.trim(0, 50_000, 10_000, 10_000).clips[0].start); assertEquals(200L, m.trim(0, 0, 0, 10_000).clips[0].end)
    }
    @Test fun fadesAtTheEnds() { val f = m.copy(fadeIn = true, fadeOut = true); assertEquals(0f, f.fadeAt(0), 0f); assertEquals(1f, f.fadeAt(5_000), 0f); assertEquals(0f, f.fadeAt(12_000), 0f) }
    @Test fun sizesAreEvenAndTurnWithTheClip() {
        assertEquals(1920 to 1080, m.size(1920, 1080, 0)); assertEquals(1080 to 1920, m.with(0) { it.copy(turn = 90) }.size(1920, 1080, 0))
        assertEquals(720 to 1280, m.copy(framing = Framing(9f / 16)).size(1920, 1080, 720))
    }
    @Test fun oneDragIsOneUndo() {
        val s = Steps<Int>(); s.changed(0, "a"); s.changed(1, "a"); s.changed(2, "a"); s.settle(); s.changed(3, "a")
        assertEquals(3, s.undo(9)); assertEquals(0, s.undo(3)); assertNull(s.undo(0)); assertEquals(3, s.redo(0))
    }

    private fun FloatArray.at(u: Float, v: Float) = (this[0] * u + this[3] * v + this[6]) to (this[1] * u + this[4] * v + this[7])
    private fun same(a: Pair<Float, Float>, x: Float, y: Float) { assertEquals(x, a.first, .001f); assertEquals(y, a.second, .001f) }
    @Test fun plainPictureIsItself() { val g = Geometry.matrix(1920f, 1080f, 1920f, 1080f, Clip(1, 0, 0, 1), Framing()); same(g.at(0f, 0f), 0f, 0f); same(g.at(1f, 1f), 1f, 1f) }
    @Test fun quarterTurnIsClockwise() {
        // Turned clockwise, what was at the bottom left is at the top left.
        val g = Geometry.matrix(1080f, 1920f, 1920f, 1080f, Clip(1, 0, 0, 1, turn = 90), Framing()); same(g.at(0f, 1f), 0f, 0f); same(g.at(1f, 1f), 0f, 1f); same(g.at(1f, 0f), 1f, 1f)
    }
    @Test fun straightenedPictureLeavesNoEmptyCorner() {
        for (deg in listOf(-20f, 7f, 33f)) for (zoom in listOf(1f, 1.7f)) {
            val f = Geometry.hold(Framing(straighten = deg, zoom = zoom, panX = .4f, panY = -.6f), 1080f, 1080f, 1920f, 1080f, 0); val g = Geometry.matrix(1080f, 1080f, 1920f, 1080f, Clip(1, 0, 0, 1), f)
            for (u in listOf(0f, 1f)) for (v in listOf(0f, 1f)) { val (x, y) = g.at(u, v); assertTrue("$deg $zoom: $x $y", x in -.001f..1.001f && y in -.001f..1.001f) }
        }
    }
    @Test fun fitShowsTheWholePicture() { val g = Geometry.matrix(1080f, 1920f, 1920f, 1080f, Clip(1, 0, 0, 1), Framing(fill = false)); val (x, y) = g.at(.5f, 1f); assertEquals(.5f, x, .001f); assertTrue(y > 1f); assertEquals(0f, g.at(0f, .5f).first, .001f) }
    @Test fun filtersKeepGreysReasonable() { for (f in Filter.all) for (r in 0..2) { val v = (f.m[r * 4] + f.m[r * 4 + 1] + f.m[r * 4 + 2]) * .5f + f.m[r * 4 + 3]; assertTrue("${f.name} $v", v in .3f..0.65f) } }
}
