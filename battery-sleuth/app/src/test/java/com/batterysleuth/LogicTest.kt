package com.batterysleuth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    @Test fun splitSharesDropByTime() {
        val tl = Timeline(listOf(
            Segment(0, 30 * MINUTE, VIDEO),
            Segment(30 * MINUTE, 60 * MINUTE, Keys.SCREEN_OFF),
            Segment(60 * MINUTE, 120 * MINUTE, VIDEO),
        ), emptyMap())
        val split = Attributor.split(tl, 0, 120 * MINUTE, 2.0).associateBy { it.key }
        assertEquals(1.5, split.getValue(VIDEO).pct, 1e-9)
        assertEquals(90 * MINUTE, split.getValue(VIDEO).ms)
        assertEquals(0.5, split.getValue(Keys.SCREEN_OFF).pct, 1e-9)
    }

    @Test fun splitWithoutUsageAccessIsUnknown() {
        val split = Attributor.split(null, 0, HOUR, 1.0)
        assertEquals(listOf(Usage(Keys.UNKNOWN, HOUR, 1.0)), split)
    }

    @Test fun timelineFindsSegments() {
        val tl = Timeline(listOf(Segment(0, 10, "a"), Segment(10, 20, "b"), Segment(25, 30, "c")), emptyMap())
        assertEquals("a", tl.at(0)?.key)
        assertEquals("b", tl.at(15)?.key)
        assertNull(tl.at(22))
        assertEquals("c", tl.at(29)?.key)
        assertNull(tl.at(30))
    }

    @Test fun formatting() {
        assertEquals("40 s", formatDuration(40_000))
        assertEquals("12 m", formatDuration(12 * MINUTE))
        assertEquals("2 h 05 m", formatDuration(2 * HOUR + 5 * MINUTE))
        assertEquals("18%", formatPct(18.4))
        assertEquals("2.5%", formatPct(2.5))
        assertEquals("<0.1%", formatPct(0.01))
        assertEquals("12% an hour", fmtRate(12.3))
        assertEquals("0.8% an hour", fmtRate(0.8))
    }

    @Test fun worstLight() {
        assertEquals(Light.RED, worst(listOf(Light.GREEN, Light.RED, Light.AMBER)))
        assertEquals(Light.AMBER, worst(listOf(Light.GREEN, Light.AMBER)))
        assertEquals(Light.NONE, worst(emptyList()))
        assertTrue(worst(listOf(Light.GREEN)) == Light.GREEN)
    }
}
