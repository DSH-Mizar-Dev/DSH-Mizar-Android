package me.shirazu.dshmizar

import me.shirazu.mizar.kit.PairedHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure state rules behind the parity-close batch: the archived read-only flag,
 * its cleanup on host-scope loss, and the model-catalog error copy.
 */
class ParityCloseStateTest {

    @Test
    fun `archived and offline selection resolves read-only only when a session is open`() {
        assertFalse(resolveSelectedSessionArchived(sessionId = null, archived = true, offlineBrowser = true))
        assertTrue(resolveSelectedSessionArchived(sessionId = "s1", archived = true, offlineBrowser = false))
        assertTrue(resolveSelectedSessionArchived(sessionId = "s1", archived = false, offlineBrowser = true))
        assertFalse(resolveSelectedSessionArchived(sessionId = "s1", archived = false, offlineBrowser = false))
    }

    @Test
    fun `host scope cleanup clears archived selection and model catalog error`() {
        val state = UiState(
            phase = Phase.READY,
            host = PairedHost(
                hostId = "host",
                hostName = "Studio",
                baseUrl = "https://relay.example/r/ROOM/",
                deviceId = "phone",
                deviceToken = "token",
            ),
            selectedSessionId = "s1",
            selectedSessionArchived = true,
            modelCatalogError = "Read timed out",
        )

        val cleared = state.withoutHostScope()

        assertNull(cleared.selectedSessionId)
        assertFalse(cleared.selectedSessionArchived)
        assertNull(cleared.modelCatalog)
        assertNull(cleared.modelCatalogError)
    }

    @Test
    fun `model catalog error copy trims detail and falls back when empty`() {
        assertEquals("Socket closed", modelCatalogErrorText("  Socket closed  ", "Could not load"))
        assertEquals("Could not load", modelCatalogErrorText(null, "Could not load"))
        assertEquals("Could not load", modelCatalogErrorText("   ", "Could not load"))
    }
}
