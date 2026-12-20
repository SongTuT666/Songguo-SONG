package com.songguomusic.app.ui.screens.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyPhotoGeometryTest {
    private fun stage(position: Float, lift: Float) =
        DailyPhotoGeometry(390f, 474f, position, 32, lift, 293f)

    @Test fun liftedPrintAndBothNeighborsKeepTheirVelocityAcrossAWholeTrack() {
        // A binary step keeps both samples equally spaced in Float coordinates.
        val step = 1f / 4096f
        val before = stage(21f - step, 1f)
        val at = stage(21f, 1f)
        val after = stage(21f + step, 1f)
        for (index in 20..22) {
            val extraction = if (index == 21) 1f else 0f
            val left = before.pose(index, extraction)
            val middle = at.pose(index, extraction)
            val right = after.pose(index, extraction)
            fun checkSlope(name: String, tolerance: Float, value: (DailyPhotoPose) -> Float) {
                val incoming = (value(middle) - value(left)) / step
                val outgoing = (value(right) - value(middle)) / step
                assertEquals("print $index $name", incoming, outgoing, tolerance)
            }
            checkSlope("x", 2f) { it.x }
            checkSlope("y", 1f) { it.y }
            checkSlope("width", 1f) { it.width }
            checkSlope("yaw", .25f) { it.yaw }
            checkSlope("roll", .25f) { it.roll }
            checkSlope("pitch", .25f) { it.pitch }
            if (index == 21) assertEquals(-177f, (right.x - left.x) / (2f * step), 2f)
        }
    }

    @Test fun releaseMatchesDragVelocityAcrossDensitiesAndLimitsFastFlicks() {
        for (density in listOf(1f, 2.625f, 3f, 4f)) {
            val spacing = 177f * density
            for (speed in listOf(-4.9f, -.25f, 0f, .25f, 4.9f)) {
                assertEquals(-speed, dailyPhotoReleaseVelocity(speed * spacing, spacing), .0001f)
            }
            val forward = dailyPhotoReleaseVelocity(-40f * spacing, spacing)
            val reverse = dailyPhotoReleaseVelocity(40f * spacing, spacing)
            assertTrue(forward in 5f..8f)
            assertEquals(-forward, reverse, .0001f)
        }
    }

    @Test fun releaseProjectsSlowDragsFlicksAndReversalsFromTheCurrentFraction() {
        assertEquals(21, dailyPhotoReleaseTarget(21.46f, .25f))
        assertEquals(22, dailyPhotoReleaseTarget(21.54f, -.25f))
        assertEquals(21, dailyPhotoReleaseTarget(21.27f, 2f))
        assertEquals(22, dailyPhotoReleaseTarget(21.29f, 2f))
        assertEquals(21, dailyPhotoReleaseTarget(21.71f, -2f))
        assertEquals(22, dailyPhotoReleaseTarget(21f, 8f))
        assertEquals(20, dailyPhotoReleaseTarget(21f, -8f))
        // A high-speed flick projects at most .54 of a track in either direction.
        assertEquals(22, dailyPhotoReleaseTarget(21.95f, 8f))
        assertEquals(23, dailyPhotoReleaseTarget(21.97f, 8f))
        assertEquals(20, dailyPhotoReleaseTarget(20.05f, -8f))
    }

    @Test fun focusAndInlayStayInsideShortTallAndWideViewports() {
        for ((w, h) in listOf(280f to 214f, 370f to 490f, 640f to 285f, 1320f to 1730f)) {
            for (count in listOf(1, 2, 18, 50)) {
                for (selected in listOf(0, count / 2, count - 1)) {
                    for (step in 0..20) {
                        val t = step / 20f
                        val geometry = DailyPhotoGeometry(w, h, selected.toFloat(), count, t, w)
                        val pose = geometry.pose(selected, t)
                        val radius = pose.width * .5f
                        assertTrue(pose.width > 0 && pose.x in radius..(w - radius))
                        assertTrue(pose.y in (pose.width * 2f / 3f)..(h - pose.width * 2f / 3f))
                        assertEquals(pose.x, geometry.center, .001f)
                        assertTrue(geometry.rail in pose.y..h)
                        assertEquals(1f, pose.focus, .0001f)
                        if (step == 20) {
                            assertEquals(w * .5f, pose.x, .001f)
                            assertTrue(pose.width >= minOf(w * .73f, h * .534f))
                        }
                    }
                }
            }
        }
    }

    @Test fun printMatchesReferenceAtRestDuringTheArcAndWhenLifted() {
        val browsing = stage(21f, 0f).pose(21, 0f)
        val turning = stage(21f, .5f).pose(21, .5f)
        val lifted = stage(21f, 1f).pose(21, 1f)
        assertEquals(241.842f, browsing.width, .01f)
        assertEquals(248f, browsing.y, .01f)
        assertEquals(202.113f, turning.x, .01f)
        assertEquals(218.659f, turning.y, .01f)
        assertEquals(281.238f, turning.width, .01f)
        assertEquals(10.8f, turning.yaw, .01f)
        assertEquals(-7.2f, turning.pitch, .01f)
        assertEquals(-3.65f, turning.roll, .01f)
        assertEquals(195f, lifted.x, .01f)
        assertEquals(245f, lifted.y, .01f)
        assertEquals(300f, lifted.width, .01f)
    }

    @Test fun movingPrintsExchangeDepthOnlyWhenSeparatedAndKeepTheRearPilesStable() {
        for (lift in listOf(0f, .5f, 1f)) {
            val before = stage(27.499f, lift)
            val after = stage(27.501f, lift)
            for (i in 25..30) {
                val a = before.pose(i, if (i == 27) 1f else 0f)
                val b = after.pose(i, if (i == 28) 1f else 0f)
                assertEquals(a.x, b.x, 1f)
                assertEquals(a.y, b.y, 1f)
                assertEquals(a.yaw, b.yaw, 1f)
                assertEquals(a.width, b.width, 1f)
            }
            for (geometry in listOf(before, after)) {
                val left = geometry.pose(27, 0f)
                val right = geometry.pose(28, 0f)
                assertTrue(left.x + left.width * .5f < right.x - right.width * .5f)
                assertTrue(left.depth > geometry.pose(26, 0f).depth)
                assertTrue(right.depth > geometry.pose(29, 0f).depth)
                assertTrue(geometry.pose(26, 0f).depth > geometry.pose(25, 0f).depth)
                assertTrue(geometry.pose(29, 0f).depth > geometry.pose(30, 0f).depth)
            }
            assertTrue(before.pose(27, 0f).depth > before.pose(28, 0f).depth)
            assertTrue(after.pose(28, 0f).depth > after.pose(27, 0f).depth)
        }
    }

    @Test fun returningFromListCanPresentFirstFrameAtEveryFocusIncludingTheLastSong() {
        for (count in listOf(1, 9, 18, 32, 64)) for (i in 0 until count) {
            val art = DailyPhotoGeometry(1312f, 1700f, i.toFloat(), count, 0f, 1104f)
            for (step in 0..40) {
                val pose = art.arrivalPose(i, step / 40f)
                assertEquals("focus $i of $count must reach the GPU", 656f, pose.x, .01f)
                assertTrue(pose.width > 0f && pose.x in pose.width / 2f..(1312f - pose.width / 2f))
                assertTrue(pose.y in pose.width * 2f / 3f..(1700f - pose.width * 2f / 3f))
            }
        }
    }

    @Test fun entranceRaisesTheStackThenSpringsBothSidesOutFromBehindThePrint() {
        val geometry = stage(15f, 0f)
        fun at(index: Int, time: Float) = geometry.arrivalPose(index, time)
        val first = at(15, 0f)
        val rest = geometry.pose(15, 0f)
        assertTrue(first.width in rest.width * .85f..rest.width * .95f)
        assertTrue(first.y > rest.y && first.pitch > 0f && first.roll < 0f)
        assertTrue(at(15, .11f).y < first.y)
        assertTrue(at(15, .33f).y < rest.y && at(15, .33f).width > rest.width)
        assertTrue(at(15, .65f).y in rest.y..(rest.y + .5f))
        for (side in listOf(-1, 1)) {
            val near = 15 + side
            val far = 15 + 2 * side
            fun offset(index: Int, t: Float) = (at(index, t).x - rest.x) * side
            val spread = offset(near, 1f)
            assertTrue(offset(near, 0f) in 0f..(first.width * .12f))
            assertEquals(offset(near, 0f), offset(near, .11f), .001f)
            assertTrue(offset(near, .16f) > offset(near, 0f))
            assertEquals(offset(far, 0f), offset(far, .16f), .001f)
            assertTrue(offset(near, .46f) in (spread * 1.03f)..(spread * 1.09f))
            assertTrue(offset(near, .79f) in (spread * .99f)..spread)
        }
        for (i in 0..50) {
            val t = i / 50f
            assertEquals(390f, at(14, t).x + at(16, t).x, .001f)
            assertTrue(at(15, t).depth > at(14, t).depth && at(15, t).depth > at(16, t).depth)
        }
    }

    @Test fun fractionalEntranceKeepsTheFocusVisibleAndPreservesSwipeHandoff() {
        for (lift in listOf(0f, .5f, 1f)) {
            for (step in 0..100) {
                val position = 30f + step / 100f
                val selected = if (step < 50) 30 else 31
                val geometry = stage(position, lift)
                for (phase in listOf(0f, .17f, .33f, .46f, .72f, 1f)) {
                    val pose = geometry.arrivalPose(selected, phase)
                    assertTrue(pose.x in 0f..390f)
                    assertEquals(pose.focus, dailyCdRackSelectionPeek(selected, position), .001f)
                    if (step == 50) {
                        val left = geometry.arrivalPose(30, phase)
                        val right = geometry.arrivalPose(31, phase)
                        assertTrue(left.x + left.width * .5f < right.x - right.width * .5f)
                        for (index in 29..31) {
                            val a = stage(30.499f, lift).arrivalPose(index, phase)
                            val b = stage(30.501f, lift).arrivalPose(index, phase)
                            assertEquals(a.x, b.x, 1f)
                            assertEquals(a.y, b.y, 1f)
                            assertEquals(a.yaw, b.yaw, 1f)
                        }
                    }
                }
            }
        }
    }

    @Test fun entranceEndsSmoothlyAtTheExactStaticPose() {
        for (lift in listOf(0f, .5f, 1f)) {
            val geometry = stage(11.25f, lift)
            for (index in 9..13) {
                val end = geometry.pose(index, lift)
                val almost = geometry.arrivalPose(index, .999f)
                assertEquals(end.x, almost.x, .001f)
                assertEquals(end.y, almost.y, .001f)
                assertEquals(end.width, almost.width, .001f)
                assertEquals(end.yaw, almost.yaw, .001f)
                assertEquals(end.pitch, almost.pitch, .001f)
                assertEquals(end.roll, almost.roll, .001f)
                assertEquals(end, geometry.arrivalPose(index, 1f))
                assertEquals(end, geometry.arrivalPose(index, 1.2f))
            }
        }
    }

    @Test fun liftedNeighborsRemainFullSizeBehindThePrintAndFanOutWhenLowered() {
        val geometry = stage(21f, 1f)
        val neighbor = geometry.pose(22, 0f)
        val rear = geometry.pose(23, 0f)
        assertEquals(222.829f, neighbor.x, .01f)
        assertEquals(249.092f, neighbor.y, .01f)
        assertEquals(266.873f, neighbor.width, .01f)
        assertEquals(-5.7f, neighbor.yaw, .01f)
        assertEquals(8.2f, neighbor.roll, .01f)
        assertEquals(.87f, neighbor.light, .001f)
        assertEquals(12.3f, rear.roll, .01f)
        assertTrue(rear.light < neighbor.light)
        assertEquals(390f - neighbor.x, geometry.pose(20, 0f).x, .01f)
        assertEquals(392.684f, stage(21f, 0f).pose(22, 0f).x, .01f)
        assertEquals(360.077f, stage(21.5f, 1f).pose(22, 0f).x, .01f)
    }
}
