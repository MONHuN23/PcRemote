package com.pcremote.client

import com.pcremote.client.ui.PercentDrag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PercentDragTest {
    @Test
    fun throttleKeepsLocalValueAndCommitsOnRelease() {
        val drag = PercentDrag()
        val sent = mutableListOf<Int>()
        drag.change(10, 0) { sent += it }
        drag.change(20, 50) { sent += it }
        drag.change(30, 100) { sent += it }
        drag.change(40, 101) { sent += it }
        assertEquals(40, drag.pending)
        drag.finish { sent += it }
        assertEquals(listOf(10, 30, 40), sent)
        assertNull(drag.pending)
    }

    @Test
    fun eachTargetStartsFreshAndFinishIsIdempotent() {
        val sent = mutableListOf<Int>()
        val first = PercentDrag()
        first.change(0, 0) { sent += it }
        first.change(1, 25) { sent += it }
        assertEquals(1, first.pending)
        val second = PercentDrag()
        assertNull(second.pending)
        second.change(99, 26) { sent += it }
        second.change(100, 50) { sent += it }
        repeat(2) { second.finish { sent += it } }
        assertEquals(listOf(0, 99, 100), sent)
    }
}
