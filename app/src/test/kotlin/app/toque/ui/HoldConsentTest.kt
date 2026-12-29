package app.toque.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Relecture du 29/12 : « Turbo quand même » ne lance rien — le doigt a quitté le bouton pour toucher la
 * question, et un Turbo parti sans appui tenu ne s'arrêterait plus en relâchant. L'accord vaut pour le
 * prochain appui maintenu seulement, et peu de temps.
 */
class HoldConsentTest {
    private var now = 0L
    private val consent = HoldConsent(validMs = 30_000) { now }

    @Test fun `sans accord, rien`() = assertFalse(consent.take())

    @Test fun `l'accord vaut pour un seul appui`() {
        consent.give()
        now = 2_000
        assertTrue(consent.take())
        assertFalse(consent.take())
    }

    @Test fun `un accord ancien ne vaut plus`() {
        consent.give()
        now = 31_000
        assertFalse(consent.take())
    }

    @Test fun `un accord retire ne vaut plus`() {
        consent.give()
        consent.clear()
        assertFalse(consent.take())
    }

    @Test fun `une horloge qui recule ne valide rien`() {
        now = 50_000
        consent.give()
        now = 10_000
        assertFalse(consent.take())
    }
}
