package app.toque.ui

import app.toque.ui.TimerRestore.Action
import org.junit.Assert.assertEquals
import org.junit.Test

/** UI-N1 : un minuteur survit à une relance de l'interface, pas à un redémarrage du robot. */
class TimerRestoreTest {
    @Test fun `pas de minuteur`() = assertEquals(Action.NONE, TimerRestore.decide(0, 0, 1_000))
    @Test fun `en cours, on le reprend`() = assertEquals(Action.ARM, TimerRestore.decide(1_000, 61_000, 30_000))
    @Test fun `passe pendant la relance, il sonne`() = assertEquals(Action.FIRE, TimerRestore.decide(1_000, 61_000, 90_000))
    @Test fun `lance avant un redemarrage du robot, oublie`() = assertEquals(Action.NONE, TimerRestore.decide(9_000_000, 9_060_000, 5_000))
    @Test fun `valeurs incoherentes, oublie`() = assertEquals(Action.NONE, TimerRestore.decide(5_000, 4_000, 4_500))
}
