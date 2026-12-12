package com.easyaprs.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class FormatTest {
    @Test
    fun agoIsNeverNegative() {
        val now = 1_000_000_000L
        assertEquals("0s ago", Format.ago(now + 5_000, now))
        assertEquals("5s ago", Format.ago(now - 5_000, now))
        assertEquals("2m ago", Format.ago(now - 120_000, now))
    }
}
