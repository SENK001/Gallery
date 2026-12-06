package com.senk.gallery.data.smart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartClassifyPlannerTest {

    private fun candidate(id: Long, dateModified: Long = 1000L) =
        ClassifyCandidate(id = id, dateTaken = dateModified, dateModified = dateModified)

    @Test
    fun `unknown ids are pending`() {
        val pending = SmartClassifyPlanner.pending(
            candidates = listOf(candidate(1), candidate(2)),
            knownDateModified = emptyMap(),
        )
        assertEquals(listOf(1L, 2L), pending.map { it.id })
    }

    @Test
    fun `unchanged ids are skipped`() {
        val pending = SmartClassifyPlanner.pending(
            candidates = listOf(candidate(1, 1000L), candidate(2, 2000L)),
            knownDateModified = mapOf(1L to 1000L, 2L to 2000L),
        )
        assertTrue(pending.isEmpty())
    }

    @Test
    fun `changed date modified is pending again`() {
        val pending = SmartClassifyPlanner.pending(
            candidates = listOf(candidate(1, 3000L)),
            knownDateModified = mapOf(1L to 1000L),
        )
        assertEquals(listOf(1L), pending.map { it.id })
    }

    @Test
    fun `candidate order is preserved`() {
        val pending = SmartClassifyPlanner.pending(
            candidates = listOf(candidate(9), candidate(3), candidate(7)),
            knownDateModified = emptyMap(),
        )
        assertEquals(listOf(9L, 3L, 7L), pending.map { it.id })
    }

    @Test
    fun `empty candidates produce empty result`() {
        assertTrue(
            SmartClassifyPlanner.pending(
                candidates = emptyList(),
                knownDateModified = mapOf(1L to 1000L),
            ).isEmpty(),
        )
    }
}
