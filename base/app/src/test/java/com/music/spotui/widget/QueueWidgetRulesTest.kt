package com.music.spotui.widget

import org.junit.Assert.assertEquals
import org.junit.Test

class QueueWidgetRulesTest {
    @Test fun bounds() {
        assertEquals(1, QueueWidgetRules.visibleRows(100))
        assertEquals(3, QueueWidgetRules.visibleRows(228))
        assertEquals(7, QueueWidgetRules.visibleRows(900))
        assertEquals(0, QueueWidgetRules.progress(12, 0))
        assertEquals(0, QueueWidgetRules.progress(-1, 100))
        assertEquals(500, QueueWidgetRules.progress(50, 100))
        assertEquals(1000, QueueWidgetRules.progress(200, 100))
        assertEquals("2:05", QueueWidgetRules.time(125000))
    }
}
