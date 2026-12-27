package app.toque.core

import app.toque.core.machine.BoardModel
import app.toque.core.protocol.ConnectCodec
import app.toque.core.protocol.SmartCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Détection du robot sur des propriétés simulées des deux modèles. */
class BoardModelTest {

    @Test fun `le Smart est reconnu à son modèle ou à sa puce`() {
        assertEquals(BoardModel.SMART, BoardModel.detect("SPM288", "mt8167", "mt8167"))
        assertEquals(BoardModel.SMART, BoardModel.detect("SPM288", "", ""))
        assertEquals(BoardModel.SMART, BoardModel.detect("", "MT8167", ""))
        assertEquals(BoardModel.SMART, BoardModel.detect("", "", "mt8167"))
    }

    @Test fun `le Connect est reconnu à sa puce`() {
        assertEquals(BoardModel.CONNECT, BoardModel.detect("", "mt6580", "mt6580"))
        assertEquals(BoardModel.CONNECT, BoardModel.detect("peu importe", "", "MT6580"))
        assertEquals(BoardModel.CONNECT, BoardModel.detect("", "mt6580", ""))
    }

    @Test fun `un robot non reconnu ou contradictoire n'est pas pris pour un Connect`() {
        assertNull(BoardModel.detect("", "", ""))
        assertNull(BoardModel.detect("Pixel 8", "zuma", "shiba"))
        assertNull(BoardModel.detect("SPM288", "mt6580", "mt6580"))
        assertNull(BoardModel.detect("", "mt6580", "mt8167"))
    }

    @Test fun `port, débit et appli d'origine de chaque modèle`() {
        assertEquals("/dev/ttyMT0", BoardModel.CONNECT.device)
        assertEquals(4800, BoardModel.CONNECT.baud)
        assertEquals("de.silpion.mc2", BoardModel.CONNECT.stockPackage)
        assertEquals("/dev/ttyMT1", BoardModel.SMART.device)
        assertEquals(9600, BoardModel.SMART.baud)
        assertEquals("com.tecpal.device.mc30", BoardModel.SMART.stockPackage)
    }

    @Test fun `le codec suit la liaison, la démo reste en protocole Connect sur un Smart`() {
        assertTrue(BoardModel.codecFor(true, BoardModel.SMART) is SmartCodec)
        assertSame(ConnectCodec, BoardModel.codecFor(true, BoardModel.CONNECT))
        assertSame(ConnectCodec, BoardModel.codecFor(false, BoardModel.SMART))
        assertSame(ConnectCodec, BoardModel.codecFor(false, null))
    }
}
