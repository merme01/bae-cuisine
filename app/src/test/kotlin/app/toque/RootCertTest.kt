package app.toque

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** APP-N5 : le certificat n'est enregistré que si `bae-root.sh` le lit à l'identique sur ce robot. */
class RootCertTest {
    private val cert = "3082" + "ab".repeat(40)

    @Test fun `meme lecture, on enregistre`() {
        assertEquals(RootCert.Action.WRITE, RootCert.decide(cert, "$cert\n"))
    }

    @Test fun `lecture differente ou vide, on efface, jamais de refus sur un lecteur douteux`() {
        assertEquals(RootCert.Action.CLEAR, RootCert.decide(cert, ""))
        assertEquals(RootCert.Action.CLEAR, RootCert.decide(cert, "3082ff"))
    }

    @Test fun `un certificat qui n'est pas de l'hexadecimal n'entre jamais dans une commande root`() {
        assertEquals(RootCert.Action.CLEAR, RootCert.decide("", ""))
        assertEquals(RootCert.Action.CLEAR, RootCert.decide("abc; rm -rf /", "abc; rm -rf /"))
    }

    @Test fun `le script refuse seulement quand les deux certificats sont connus et differents`() {
        val s = File("../tools/robot/bae-root.sh").readText()
        assertTrue(s.contains("[ -n \"\$C\" ] && [ -n \"\$E\" ] && [ \"\$C\" != \"\$E\" ]"))
        assertTrue("le mode de lecture utilisé par Bae doit exister", s.contains("if [ \"\$1\" = cert ]; then cert; exit 0; fi"))
        assertTrue(s.contains(RootCert.FILE))
    }
}
