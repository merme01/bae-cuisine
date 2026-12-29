package app.toque.core.machine

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** Couleur de l'anneau lumineux du robot (rouge, vert, bleu de 0 à 255). */
data class Rgb(val r: Int, val g: Int, val b: Int)

/**
 * Couleur de l'anneau **au repos**, choisie par la personne (Réglages › Sons et lumière). Seul le repos se
 * personnalise : les couleurs qui disent quelque chose (bol chaud, alerte, à toi, tourne…) restent fixes,
 * pour qu'on les reconnaisse toujours.
 */
enum class IdleColor(val rgb: Rgb) {
    EMBER(Rgb(255, 70, 0)), NIGHT_BLUE(Rgb(20, 60, 255)), MINT(Rgb(0, 255, 140)), VIOLET(Rgb(150, 0, 255)),
    PINK(Rgb(255, 40, 150)), WARM_WHITE(Rgb(255, 190, 120)), RAINBOW(Rgb(255, 0, 0)), OFF(Rgb(0, 0, 0));

    companion object {
        /** Lu dans les réglages ; inconnu ou absent : la braise d'origine. */
        fun of(name: String?): IdleColor = values().firstOrNull { it.name == name } ?: EMBER
    }
}

/** Lumière au repos : [color] à [level] % (10 à 100). */
class RingTheme(val color: IdleColor, level: Int) {
    val level: Int = level.coerceIn(10, 100)

    companion object {
        /** La braise orange à 35 % : la lumière d'avant le choix. */
        val DEFAULT = RingTheme(IdleColor.EMBER, 35)
        /** Un tour d'arc-en-ciel. */
        const val RAINBOW_MS = 24_000L
    }
}

/** Ce que montre l'anneau lumineux, du plus urgent au moins urgent. */
enum class LedMode { FAULT, HOT_LID, REFUSED, WEIGHING, COUNTDOWN, PHONE, YOUR_TURN, PAUSED, HEATING, RUNNING, DONE, ATTENTION, TOUCH, IDLE, OFF }

/** Choix de la lumière d'après l'état du robot : logique pure, testée, sans accès au matériel. */
object LedLogic {

    /** [phase] : étape de la cuisson pilotée (add, hand = à toi de jouer ; done = terminé), vide sinon. */
    fun mode(s: Snapshot, phase: String, doneMs: Long, touchMs: Long, refusedMs: Long = -1, phoneMs: Long = -1, weighing: Boolean = false): LedMode = when {
        s.hasFault || s.link == LinkState.LOST -> LedMode.FAULT
        s.hasSample && s.lidOpen && s.actualTempC >= Limits.HOT_C -> LedMode.HOT_LID
        refusedMs in 0 until REFUSED_MS -> LedMode.REFUSED
        phoneMs in 0 until PHONE_MS -> LedMode.PHONE
        phase == "add" && weighing -> LedMode.WEIGHING
        phase == "countdown" || (s.running && s.totalMs > 30_000 && s.remainingMs in 1..LAST_MS) -> LedMode.COUNTDOWN
        phase == "add" || phase == "hand" -> LedMode.YOUR_TURN
        s.state == JobState.PAUSED || phase == "paused" -> LedMode.PAUSED
        s.running && (s.heaterOn || s.jobTempLevel > 0) -> LedMode.HEATING
        s.running || s.turboActive -> LedMode.RUNNING
        phase == "done" || doneMs in 0 until DONE_MS -> LedMode.DONE
        s.link == LinkState.ARMING -> LedMode.ATTENTION
        touchMs in 0 until TOUCH_MS -> LedMode.TOUCH
        else -> LedMode.IDLE
    }

    /**
     * Couleur à l'instant [t] (ms).
     *
     * [hot] : contenu à traiter comme chaud, tel que le contrôleur le publie (`Snapshot.hot`). Seul
     * [LedMode.IDLE] s'en sert, pour le rouge « ne touche pas le fond » ; [tempC] ne sert plus qu'à
     * choisir la teinte de la chauffe, où une consigne est en cours et où la base mesure.
     *
     * **Sans valeur par défaut, volontairement** : un `false` implicite ramènerait la braise orange sur
     * un bol brûlant, en silence et sans erreur de compilation, sur une base qui n'a pas de mesure à
     * donner. Un appelant qui l'oublie doit être arrêté par le compilateur.
     */
    fun color(m: LedMode, tempC: Int, t: Long, ratio: Double, hot: Boolean, theme: RingTheme = RingTheme.DEFAULT): Rgb = when (m) {
        LedMode.REFUSED -> if (t / 120 % 2 == 0L) Rgb(255, 0, 0) else Rgb(0, 0, 0)
        LedMode.WEIGHING -> weigh(ratio, t)
        LedMode.COUNTDOWN -> scale(Rgb(255, 255, 255), if (t % 1000 < 350) 1.0 else 0.12)
        LedMode.PHONE -> scale(Rgb(0, 200, 255), if (t / 180 % 2 == 0L) 1.0 else 0.1)
        LedMode.FAULT -> if (t / 300 % 2 == 0L) Rgb(255, 0, 0) else Rgb(0, 0, 0)
        LedMode.HOT_LID -> if (t / 250 % 2 == 0L) Rgb(255, 30, 0) else Rgb(60, 5, 0)
        LedMode.YOUR_TURN -> scale(Rgb(255, 170, 0), pulse(t, 1000, 0.15))
        LedMode.PAUSED -> scale(Rgb(255, 170, 0), pulse(t, 3000, 0.25))
        LedMode.HEATING -> scale(heat(tempC), pulse(t, 2600, 0.55))
        LedMode.RUNNING -> scale(Rgb(0, 140, 255), pulse(t, 1800, 0.4))
        LedMode.DONE -> scale(Rgb(0, 255, 40), pulse(t, 1400, 0.2))
        LedMode.ATTENTION -> scale(Rgb(255, 255, 255), pulse(t, 1200, 0.2))
        LedMode.TOUCH -> Rgb(255, 110, 20)
        // au repos : braise orange ; bol encore chaud : rouge fixe, on sait qu'il ne faut pas toucher le
        // fond. Le verdict vient du contrôleur ([hot]) et non du seul [tempC] : une base qui annonce
        // 0 °C hors chauffe laissait l'anneau en braise orange sur un bol brûlant.
        // La couleur du repos est celle choisie ([theme]) ; le rouge du bol chaud, lui, ne se choisit pas.
        LedMode.IDLE -> if (hot) scale(Rgb(255, 0, 0), 0.5) else scale(idle(theme.color, t), theme.level / 100.0)
        LedMode.OFF -> Rgb(0, 0, 0)
    }

    /**
     * Écran en veille : l'anneau s'éteint avec lui quand rien ne se passe (repos, éclat du bouton,
     * « c'est prêt », liaison en attente). Tout ce qui demande la main ou signale un danger reste
     * visible, et le rouge « ne touche pas le fond » d'un bol dont la chaleur est **mesurée** aussi.
     *
     * [measuredHot] et non `Snapshot.hot` : sur le Smart, la présomption de contenu chaud reste armée
     * tant que personne n'a déclaré le bol froid (sa sonde ne mesure rien au repos). Elle gardait
     * l'anneau allumé, écran éteint, presque tout le temps : constaté sur le Smart de référence le
     * 29/12 (bouton Veille, anneau resté allumé). L'écran rallumé, le rouge de la présomption revient.
     */
    fun asleep(m: LedMode, screenOn: Boolean, measuredHot: Boolean): LedMode = when {
        screenOn -> m
        m == LedMode.IDLE && measuredHot -> m
        m == LedMode.IDLE || m == LedMode.TOUCH || m == LedMode.DONE || m == LedMode.ATTENTION -> LedMode.OFF
        else -> m
    }

    /**
     * Ligne de shell qui pose [c] sur les trois LED de [dir] (`/sys/class/leds`).
     *
     * L'espace avant `>` est **indispensable** : `echo 0>fichier` se lit « redirige l'entrée 0 vers
     * fichier » et n'écrit rien ; un chiffre seul collé à `>` est un numéro de descripteur. L'ancienne
     * ligne, sans espace, n'écrivait jamais une composante de 0 à 9 : l'anneau ne s'éteignait jamais et
     * gardait des teintes fausses (constaté sur le Smart le 29/12, et vrai aussi sur le Connect).
     */
    fun shellLine(c: Rgb, dir: String): String =
        "echo ${c.r} > $dir/red/brightness; echo ${c.g} > $dir/green/brightness; echo ${c.b} > $dir/blue/brightness\n"

    /** Couleur du repos à l'instant [t] : fixe, sauf l'arc-en-ciel qui tourne lentement. */
    private fun idle(c: IdleColor, t: Long): Rgb =
        if (c == IdleColor.RAINBOW) hue((t % RingTheme.RAINBOW_MS).toDouble() / RingTheme.RAINBOW_MS) else c.rgb

    /** Teinte pure, [h] de 0 à 1 (rouge, jaune, vert, cyan, bleu, magenta). */
    private fun hue(h: Double): Rgb {
        val x = h * 6
        val f = x - kotlin.math.floor(x)
        return when (x.toInt() % 6) {
            0 -> mix(Rgb(255, 0, 0), Rgb(255, 255, 0), f)
            1 -> mix(Rgb(255, 255, 0), Rgb(0, 255, 0), f)
            2 -> mix(Rgb(0, 255, 0), Rgb(0, 255, 255), f)
            3 -> mix(Rgb(0, 255, 255), Rgb(0, 0, 255), f)
            4 -> mix(Rgb(0, 0, 255), Rgb(255, 0, 255), f)
            else -> mix(Rgb(255, 0, 255), Rgb(255, 0, 0), f)
        }
    }

    /** Le repos est-il une lumière fixe avec ce thème ? (L'arc-en-ciel demande des images.) */
    fun stillIdle(theme: RingTheme) = theme.color != IdleColor.RAINBOW

    /** Lumière fixe : rien à rafraîchir. */
    fun still(m: LedMode) = m == LedMode.IDLE || m == LedMode.TOUCH || m == LedMode.OFF

    /** Du bleu (tiède) au rouge (130 °C) en passant par l'orange. */
    fun heat(tempC: Int): Rgb {
        val x = ((tempC - 25) / 95.0).coerceIn(0.0, 1.0)
        return if (x < 0.4) mix(Rgb(0, 110, 255), Rgb(255, 120, 0), x / 0.4) else mix(Rgb(255, 120, 0), Rgb(255, 0, 0), (x - 0.4) / 0.6)
    }

    /** Pesée : bleu quand il manque beaucoup, vert fixe dans la cible (± 5 %), rouge battant si on a dépassé. */
    fun weigh(ratio: Double, t: Long): Rgb = when {
        ratio > 1.05 -> scale(Rgb(255, 0, 0), pulse(t, 500, 0.2))
        ratio >= 0.95 -> Rgb(0, 255, 40)
        else -> mix(Rgb(0, 60, 255), Rgb(0, 220, 120), ratio.coerceIn(0.0, 1.0))
    }

    private fun pulse(t: Long, period: Long, low: Double): Double =
        low + (1 - low) * (0.5 + 0.5 * sin(2 * PI * (t % period) / period))

    private fun scale(c: Rgb, k: Double) = Rgb((c.r * k).roundToInt(), (c.g * k).roundToInt(), (c.b * k).roundToInt())

    private fun mix(a: Rgb, b: Rgb, x: Double) = Rgb(
        (a.r + (b.r - a.r) * x).roundToInt(), (a.g + (b.g - a.g) * x).roundToInt(), (a.b + (b.b - a.b) * x).roundToInt())

    const val DONE_MS = 60_000L
    const val TOUCH_MS = 500L
    const val REFUSED_MS = 720L
    const val PHONE_MS = 1_440L
    const val LAST_MS = 10_000L
}
