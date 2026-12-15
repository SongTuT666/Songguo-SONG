package com.songguomusic.app.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueFollowMotionTest {
    @Test fun initialAnchorKeepsOnePrecedingSongAndHandlesEmptyQueues() {
        assertEquals(0, queueFollowAnchor(-1, 0))
        assertEquals(0, queueFollowAnchor(0, 1))
        assertEquals(0, queueFollowAnchor(1, 2))
        assertEquals(870, queueFollowAnchor(871, 872))
        assertEquals(0, queueFollowAnchor(872, 872))
    }

    @Test fun nearbySwitchesAccountForPartialRowsInBothDirections() {
        val next = queueFollowStep(16, 15, 29, 204, 1420)
        val previous = queueFollowStep(14, 15, 29, 204, 1420)
        assertEquals(175f, next.distance)
        assertEquals(-233f, previous.distance)
        assertFalse(next.distant)
        assertFalse(previous.distant)
        assertEquals(-29f, queueFollowStep(15, 15, 29, 204, 1420).distance)
        assertEquals(0f, queueFollowStep(15, 15, 0, 204, 1420).distance)
    }

    @Test fun distantShuffleIsBoundedAndAnAdjacentSkipStaysContinuousEvenInAShortViewport() {
        assertTrue(queueFollowStep(870, 0, 0, 204, 1420).distant)
        assertTrue(queueFollowStep(0, 870, 0, 204, 1420).distant)
        assertFalse(queueFollowStep(869, 870, 195, 204, 200).distant)
        assertTrue(queueFollowStep(8, 2, 0, 204, 1420).durationMs in 280..450)
    }
}
