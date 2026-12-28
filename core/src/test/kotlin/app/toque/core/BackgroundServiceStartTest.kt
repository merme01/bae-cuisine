package app.toque.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `startService` est **interdit en arrière-plan depuis Android 8** : le système y lève
 * `IllegalStateException: Not allowed to start service … app is in background`. Sur le Smart,
 * l'appel de `BootReceiver` faisait sauter le receveur de démarrage entier, et celui du serveur
 * web faisait échouer le démarrage du serveur (journal du robot, 24/12 à 19 h 31 min 22).
 *
 * Pourquoi un essai sur le **texte des sources** : ce dépôt n'a ni Robolectric ni AndroidX, un
 * `BroadcastReceiver` ne peut donc pas être instancié dans un essai unitaire, et l'exception
 * vient du système, pas de notre code — il n'y a rien à simuler. Ce qui se vérifie, en revanche,
 * c'est qu'aucun `startService` nu ne subsiste dans un code susceptible de tourner en
 * arrière-plan. C'est une affirmation réelle : elle échoue sur le dépôt d'avant le correctif.
 */
class BackgroundServiceStartTest {

    private val sources = File("../app/src/main/kotlin")

    /**
     * Les fichiers où un `startService` nu reste légitime parce que l'appel part **toujours** d'une
     * activité au premier plan. `ReturnBubble` est démarré par `MainActivity` quand l'utilisateur
     * quitte Bae pour l'appli d'origine ; en faire un service de premier plan ajouterait une
     * notification permanente, sur un robot dont la barre de notification n'est pas visible, pour
     * un simple bouton flottant.
     */
    private val foregroundOnly = setOf("ReturnBubble.kt")

    private fun kotlinFiles(): List<File> {
        assertTrue("sources introuvables : ${sources.absolutePath}", sources.isDirectory)
        val found = sources.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.toList()
        // Sans cette borne, un dossier mal localisé rendrait l'essai vert sans rien vérifier.
        assertTrue("aucune source trouvée dans ${sources.absolutePath}", found.size > 20)
        return found
    }

    /** Un `startService(` qui n'est ni un `startForegroundService(` ni un `stopService(`. */
    private val bareStartService = Regex("""(?<!Foreground)\bstartService\(""")
    /** `SDK_INT >= 26` (branche moderne à côté) ou `SDK_INT < 26` (sortie anticipée du Connect). */
    private val versionGuard = Regex("""SDK_INT\s*(>=|<)\s*26""")

    /**
     * La garde se juge **à la ligne, pas au fichier**. Chercher `SDK_INT >= 26` n'importe où dans le
     * fichier exempterait à jamais les deux fichiers mêmes où le défaut a vécu : chacun contient
     * légitimement un `startService` nu dans sa branche `< 26`, donc aussi le jeton de la garde. On
     * exige que la garde soit **sur la ligne de l'appel ou dans les cinq qui précèdent**, ce qui est
     * vrai des deux occurrences légitimes d'aujourd'hui et faux d'un appel réintroduit ailleurs.
     */
    private fun unguardedStartServiceLines(file: File): List<String> {
        val lines = file.readLines()
        return lines.indices.filter { i ->
            bareStartService.containsMatchIn(lines[i]) &&
                !lines.subList(maxOf(0, i - 5), i + 1).any { versionGuard.containsMatchIn(it) }
        }.map { "${file.name}:${it + 1}" }
    }

    @Test fun `aucun startService nu hors du premier plan`() {
        val offenders = kotlinFiles()
            .filter { it.name !in foregroundOnly }
            .flatMap { unguardedStartServiceLines(it) }
        assertTrue(
            "startService sans garde de version ni premier plan garanti : $offenders — " +
                "Android 8 y lève IllegalStateException et fait sauter le receveur ou le serveur appelant",
            offenders.isEmpty(),
        )
    }

    /**
     * Le pendant de l'essai précédent : il ne suffit pas qu'aucun `startService` nu ne traîne, il
     * faut aussi que les deux branches gardées existent toujours, faute de quoi l'essai ci-dessus
     * deviendrait vert en ne vérifiant plus rien du tout.
     */
    @Test fun `les deux branches de version attendues sont bien la`() {
        val guarded = kotlinFiles()
            .filter { it.name !in foregroundOnly }
            .filter { bareStartService.containsMatchIn(it.readText()) }
            .map { it.name }
            .sorted()
        assertEquals(
            "la branche Android 6 de l'aiguillage a disparu ou s'est déplacée : le Connect ne doit pas régresser",
            listOf("Services.kt", "SyncService.kt"), guarded,
        )
    }

    /**
     * `startForegroundService` oblige le service visé à appeler `startForeground` dans les cinq
     * secondes, faute de quoi Android 8 tue le processus — ce qui serait pire que l'exception
     * corrigée. Le seul service démarré ainsi est la base moteur, qui le fait déjà depuis son
     * `onCreate` parce qu'une cuisson ne doit jamais être interrompue par le système. Si cette
     * ligne disparaissait, le robot mourrait au démarrage : d'où cet essai.
     */
    @Test fun `le service demarre au premier plan s'y met bien lui-meme`() {
        val service = File("../app/src/main/kotlin/app/toque/machine/MachineService.kt")
        assertTrue("introuvable : ${service.absolutePath}", service.isFile)
        val lines = service.readLines()
        val onCreate = lines.indexOfFirst { it.contains("override fun onCreate()") }
        assertTrue("MachineService n'a plus de onCreate", onCreate >= 0)
        // Le corps de onCreate s'arrête à la première accolade fermante en colonne 4 (style du dépôt).
        val end = (onCreate + 1 until lines.size).firstOrNull { lines[it] == "    }" } ?: lines.size
        val body = lines.subList(onCreate, end)
        val at = body.indices.filter { body[it].contains("startForeground(") }
        assertEquals(
            "startForeground doit être appelé une fois, directement dans onCreate : " +
                "startForegroundService tue le processus sans lui au bout de 5 s (ANR au démarrage)",
            1, at.size,
        )
        val call = body[at[0]]
        // L'appel doit être au premier niveau du corps de la méthode, soit 8 espaces d'indentation
        // dans un dépôt indenté de 4 : plus profond, il est dans un `if`, une boucle ou un lambda,
        // donc conditionnel, donc l'ANR revient dans les cas où il ne passe pas. On affirme sur
        // l'indentation parce que juger « inconditionnel » autrement demanderait de lire la
        // structure du Kotlin ; c'est le repère le plus fidèle qu'un essai de texte puisse viser,
        // et le style du dépôt le rend stable (la délimitation du corps ci-dessus s'y fie déjà).
        assertEquals(
            "l'appel à startForeground n'est plus au premier niveau de onCreate (donc conditionnel) : ${call.trim()}",
            "        startForeground(", call.take(24),
        )
        // Un `return` au-dessus le rendrait conditionnel tout autant, sans changer son indentation.
        // On cherche le mot où qu'il soit sur la ligne, et pas seulement en tête : `if (!x) return`
        // et `val y = z ?: return` sont les formes usuelles en Kotlin et sortent aussi bien.
        val early = body.subList(0, at[0]).filter { Regex("""\breturn\b""").containsMatchIn(it) }
        assertTrue("une sortie anticipée précède startForeground dans onCreate : $early", early.isEmpty())
    }

    /**
     * [app.toque.core.Startup] mis à part, `startForegroundServiceSafely` est une fonction
     * d'extension générale : rien n'empêche de la pointer vers un service ordinaire, et le système
     * tuerait alors le processus par ANR au bout de cinq secondes — pire que l'exception corrigée.
     * Sa KDoc le dit ; cet essai le tient. Le seul service qui appelle `startForeground` dans son
     * `onCreate` est la base moteur : c'est donc le seul que l'on a le droit de démarrer ainsi.
     */
    @Test fun `seul le service de pilotage est demarre au premier plan`() {
        val calls = kotlinFiles()
            .filter { it.name != "Services.kt" }   // la déclaration de la fonction elle-même
            .flatMap { f ->
                val lines = f.readLines()
                lines.withIndex().filter { it.value.contains("startForegroundServiceSafely(") }.map { Triple(f.name, it, lines) }
            }
        assertTrue("plus aucun appel à startForegroundServiceSafely : le correctif a disparu", calls.size >= 2)
        for ((name, line, lines) in calls) {
            assertTrue(
                "$name:${line.index + 1} démarre au premier plan un service autre que MachineService : ${line.value.trim()}",
                lines.subList(maxOf(0, line.index - 3), line.index + 1).any { it.contains("MachineService::class.java") },
            )
        }
    }
}
