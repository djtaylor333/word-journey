package com.djtaylor.wordjourney.domain.model

import org.junit.Assert.*
import org.junit.Test

class ChemistryElementsTest {
    @Test
    fun `catalog contains 118 unique elements and symbols`() {
        val words = (1..ChemistryElements.size).map(ChemistryElements::word)
        assertEquals(118, words.size)
        assertEquals(118, words.toSet().size)
        assertEquals(118, words.mapNotNull(ChemistryElements::symbol).toSet().size)
        assertEquals("H", ChemistryElements.symbol("HYDROGEN"))
        assertEquals("Og", ChemistryElements.symbol("OGANESSON"))
        assertNotEquals("HYDROGEN", words.first())
    }
}