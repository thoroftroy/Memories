package dev.wonderdesk.memories

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextMatchTest {
    @Test fun exactBeatsNear() {
        assertEquals(4, TextMatch.score("receipt", "receipt"))
        assertEquals(3, TextMatch.score("rece", "receipt"))
        assertEquals(2, TextMatch.score("ceip", "receipt"))
        assertEquals(1, TextMatch.score("receipt", "recelpt"))
        assertEquals(1, TextMatch.score("receipt", "receiqt"))
    }
    @Test fun lookAlikes() {
        assertEquals(1, TextMatch.score("total", "t0tal"))
        assertEquals(1, TextMatch.score("modern", "modem"))
        assertEquals(1, TextMatch.score("wifi", "wlfl"))
    }
    @Test fun noWildGuesses() {
        assertEquals(0, TextMatch.score("cat", "car"))
        assertEquals(0, TextMatch.score("milk", "mill"))
        assertEquals(0, TextMatch.score("1234", "1235"))
        assertEquals(0, TextMatch.score("receipt", "recipe"))
    }
    @Test fun accentsAndSplitting() {
        assertEquals(listOf("cafe", "ole", "12", "50"), TextMatch.words("Café Olé, 12.50"))
        assertEquals(3, TextMatch.distance("abc", "xyz", 2))
        assertTrue(TextMatch.distance("kitten", "sitten", 2) == 1)
    }
}
