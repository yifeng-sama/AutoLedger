package com.autoledger.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LedgerDialogsAaTest {
    @Test
    fun halfCentsForAa_roundsCleanly() {
        assertEquals(0L, halfCentsForAa(0L))
        assertEquals(0L, halfCentsForAa(-100L))
        assertEquals(5000L, halfCentsForAa(10000L))
        assertEquals(4425L, halfCentsForAa(8850L))
        assertEquals(501L, halfCentsForAa(1001L))
        assertEquals("50.00", formatYuanInput(halfCentsForAa(10000L)))
        assertEquals("44.25", formatYuanInput(halfCentsForAa(8850L)))
        assertEquals("", formatYuanInput(0L))
    }
}
