package com.youtubelite.app

import com.youtubelite.app.data.SearchHistory
import com.youtubelite.app.ui.VoiceSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchHistoryTest {
    private var saved = ""
    private fun open() = SearchHistory({ saved }, { saved = it })

    @Test
    fun mostraAsCincoUltimasDaMaisNovaParaAMaisAntiga() {
        val h = open()
        (1..7).forEach { h.record("m$it") }
        assertEquals(listOf("m7", "m6", "m5", "m4", "m3"), h.recent())
        assertEquals(h.recent(), open().recent())
    }

    @Test
    fun maisPesquisadasPorQuantidadeSemAsUnicas() {
        val h = open()
        listOf("rock", "samba", "rock", "samba", "rock", "jazz").forEach(h::record)
        assertEquals(listOf("rock", "samba"), h.mostSearched())
    }

    @Test
    fun juntaMaiusculasEEspacosEIgnoraVazio() {
        val h = open()
        listOf("Legião  Urbana", " legião urbana ", "  ").forEach(h::record)
        assertEquals(listOf("legião urbana"), h.recent())
        assertEquals(listOf("legião urbana"), h.mostSearched())
    }

    @Test
    fun vozUsaAOpcaoMaisProvavel() {
        assertEquals("Legião Urbana", VoiceSearch.bestMatch(listOf(" ", "Legião Urbana.", "legião")))
        assertEquals("", VoiceSearch.bestMatch(null))
    }

    @Test
    fun filtraRemoveELimpa() {
        val h = open()
        listOf("rock", "pop rock", "jazz").forEach(h::record)
        assertEquals(listOf("pop rock", "rock"), h.recent("ROCK"))
        h.remove("rock")
        assertEquals(listOf("jazz", "pop rock"), open().recent())
        h.clear()
        assertTrue(open().recent().isEmpty())
    }

    @Test
    fun arquivoEstragadoNaoDerrubaEHistoricoTemLimite() {
        saved = "{quebrado"
        val h = open()
        assertTrue(h.recent().isEmpty())
        repeat(150) { h.record("q$it") }
        assertEquals(SearchHistory.MAX_ENTRIES, h.recent(limit = 999).size)
    }
}
