package com.autoledger.ui

import com.autoledger.data.AaSplitCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test
    fun aaSplitCalculator_computesMultiPersonSplitAndPartialSettlement() {
        // 4 人含自己 AA ¥200 -> 每人 ¥50，别人 3 人共欠 ¥150，自己承担 ¥50
        val s1 = AaSplitCalculator.computeSplit(20000L, 4, includeSelf = true)
        assertEquals(4, s1.totalPeople)
        assertEquals(3, s1.owedPeople)
        assertEquals(5000L, s1.perPersonCents)
        assertEquals(15000L, s1.totalOwedCents)
        assertEquals(5000L, s1.selfCostCents)

        // 先核销 1 人 -> 收 ¥50，未结清
        val (add1, done1) = AaSplitCalculator.computePartialSettleCents(
            totalOwedCents = 15000L,
            owedPeople = 3,
            perPersonCents = 5000L,
            alreadySettledPeople = 0,
            alreadySettledCents = 0L,
            settlePeopleCount = 1
        )
        assertEquals(5000L, add1)
        assertFalse(done1)

        // 再核销剩 2 人 -> 收 ¥100，全部结清
        val (add2, done2) = AaSplitCalculator.computePartialSettleCents(
            totalOwedCents = 15000L,
            owedPeople = 3,
            perPersonCents = 5000L,
            alreadySettledPeople = 1,
            alreadySettledCents = 5000L,
            settlePeopleCount = 2
        )
        assertEquals(10000L, add2)
        assertTrue(done2)

        // 3 人全额代垫 ¥100 -> 每人 ¥33.33，最后 2 人收齐尾差补足 ¥100
        val s2 = AaSplitCalculator.computeSplit(10000L, 3, includeSelf = false)
        assertEquals(3, s2.owedPeople)
        assertEquals(3333L, s2.perPersonCents)
        val (pAdd, pDone) = AaSplitCalculator.computePartialSettleCents(
            totalOwedCents = 10000L,
            owedPeople = 3,
            perPersonCents = 3333L,
            alreadySettledPeople = 1,
            alreadySettledCents = 3333L,
            settlePeopleCount = 2
        )
        assertEquals(6667L, pAdd)
        assertTrue(pDone)
    }
}
