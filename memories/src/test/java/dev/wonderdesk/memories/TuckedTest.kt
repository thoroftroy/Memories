package dev.wonderdesk.memories

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TuckedTest {
    private val home = "Documents/Ripple Folders/"
    @Test fun onlySyncedFoldersAreFromTheComputer() {
        assertEquals("Ripple/Game/art", Tucked.computerPath(home + "Ripple/Game/art/"))
        assertEquals("Ripple Folders", Tucked.computerPath(home))
        listOf("DCIM/Camera/", "Download/Ripple/", "Documents/", "Documents/Ripple Folders 2/", "").forEach { assertNull(it, Tucked.computerPath(it)) }
    }
    @Test fun aFolderHoldsItsSubfoldersButNotItsNamesake() {
        assertTrue(Tucked.inside(home + "Ripple/", "Ripple")); assertTrue(Tucked.inside(home + "Ripple/Game/", "Ripple"))
        assertFalse(Tucked.inside(home + "Ripple 2/", "Ripple")); assertFalse(Tucked.inside("DCIM/Ripple/", "Ripple"))
    }
    @Test fun subfoldersAreCountedWithEverythingInThem() {
        val l = listOf("Ripple/", "Ripple/Game/", "Ripple/Game/art/", "Ripple/bugs/", "Ripple 2/x/").map { home + it } + "DCIM/Camera/"
        assertEquals(listOf("bugs" to 1, "Game" to 2), Tucked.below(l, "Ripple"))
        assertEquals(listOf("art" to 1), Tucked.below(l, "Ripple/Game"))
    }
}
