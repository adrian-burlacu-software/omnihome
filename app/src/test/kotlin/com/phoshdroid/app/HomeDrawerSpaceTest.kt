package com.phoshdroid.app

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class HomeDrawerSpaceTest {
    @Test fun `a short landscape window makes room for the first search result as the keyboard rises`() {
        for (adding in listOf(false, true)) {
            val full = HomeDrawerSpace(230, adding)
            assertTrue(full.tabs)
            assertEquals(adding, full.hint)
            val typing = HomeDrawerSpace(76, adding)
            assertFalse(typing.tabs)
            assertFalse(typing.hint)
        }
    }

    @Test fun `available space always preserves a result before spending it on tabs or instructions`() {
        for (height in 56..400) {
            val add = HomeDrawerSpace(height, adding = true)
            val browse = HomeDrawerSpace(height, adding = false)
            val controls = (if (add.tabs) 64 else 0) + (if (add.hint) 36 else 0)
            assertTrue(height - controls >= 56)
            assertEquals(browse.tabs, add.tabs)
            assertFalse(browse.hint)
        }
    }
}
