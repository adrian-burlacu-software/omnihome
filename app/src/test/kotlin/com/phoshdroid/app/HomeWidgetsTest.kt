package com.phoshdroid.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HomeWidgetsTest {
    @Test fun `fixed widget axis uses target cells even when pixel defaults differ`() {
        assertEquals(WidgetSpan(2, 2, 2), WidgetSpan.resolve(4, 120f, 24, 2, 300, 100, 500, false))
    }

    @Test fun `legacy widget size includes host padding and rounds up to a full cell`() {
        assertEquals(WidgetSpan(3, 2, 4), WidgetSpan.resolve(4, 100f, 16, 0, 185, 85, 0, true))
        assertEquals(WidgetSpan(2, 1, 4), WidgetSpan.resolve(4, 100f, 16, 0, 184, 84, 0, true))
    }

    @Test fun `provider resize cap rounds down and an explicit zero permits one cell`() {
        assertEquals(WidgetSpan(2, 1, 3), WidgetSpan.resolve(5, 120f, 20, 2, 200, 0, 400, true))
        assertEquals(WidgetSpan(3, 1, 4), WidgetSpan.resolve(4, 166f, 28, 3, 198, 0, 0, true))
        assertEquals(WidgetSpan(2, 1, 2), WidgetSpan.resolve(5, 120f, 20, 3, 200, 60, 300, true))
    }

    @Test fun `out of range metadata still produces a usable span on a narrow cover display`() {
        for (target in listOf(-2, 0, 2, 4, 8)) {
            for (dimension in listOf(-1, 0, 123, 999, Int.MAX_VALUE)) {
                val span = WidgetSpan.resolve(4, 63.5f, 12, target, dimension, dimension, dimension, true)
                assertTrue(span.min in 1..4 && span.max in span.min..4 && span.initial in span.min..span.max)
            }
        }
    }
}
