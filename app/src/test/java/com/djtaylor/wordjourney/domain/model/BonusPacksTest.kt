package com.djtaylor.wordjourney.domain.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class BonusPacksTest {
    private fun asset(name: String) = Json.parseToJsonElement(File("src/main/assets/$name").readText()).jsonObject

    @Test
    fun `biology and physics have 200 unique 5 to 12 letter words with definitions`() {
        for (pack in listOf(BonusPacks.BIOLOGY, BonusPacks.PHYSICS)) {
            val words = (1..pack.size).map(pack::word)
            assertEquals(200, pack.size)
            assertEquals(200, words.toSet().size)
            assertTrue(words.all { it.matches(Regex("[A-Z]{5,12}")) })
            assertTrue(words.all { !pack.hint(it).isNullOrBlank() })
        }
    }

    @Test
    fun `bonus pack levels are shuffled and chemistry keeps its original order`() {
        assertNotEquals(BiologyTerms.entries.first().first, BonusPacks.BIOLOGY.word(1))
        assertNotEquals(PhysicsTerms.entries.first().first, BonusPacks.PHYSICS.word(1))
        assertEquals((1..118).map(ChemistryElements::word), (1..118).map(BonusPacks.CHEMISTRY::word))
    }

    @Test
    fun `long word dictionary supports guesses up to 13 letters`() {
        val long = asset("valid_words_long.json")
        for (length in 8..13) assertTrue(long[length.toString()]!!.jsonArray.size > 1000)
        assertTrue(long["8"]!!.jsonArray.any { it.jsonPrimitive.content == "COMPUTER" })
    }

    @Test
    fun `every limited-time themed word has a definition for the define tool`() {
        val definitions = asset("daily_word_definitions.json").keys.toMutableSet()
        asset("words.json").values.forEach { list ->
            list.jsonArray.forEach { entry ->
                val item = entry as JsonObject
                if (item["definition"]?.jsonPrimitive?.content.orEmpty().isNotBlank()) {
                    definitions += item["word"]!!.jsonPrimitive.content.uppercase()
                }
            }
        }
        val missing = SeasonalWordPacks.availableSeasonKeys.flatMap { key ->
            (1..SeasonalWordPacks.packSize(key)).map { SeasonalWordPacks.getWord(key, it) }
        }.filter { it !in definitions && SeasonalWordPacks.extraDefinition(it) == null }
        assertEquals(emptyList<String>(), missing)
    }
}
