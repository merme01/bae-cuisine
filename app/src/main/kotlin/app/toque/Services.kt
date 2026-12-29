package app.toque

import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Démarrage d'un service **qui se met lui-même au premier plan**, depuis n'importe quel état de
 * l'appli — receveur de démarrage, alarme réveillée à 3 h 30, serveur web de l'appli téléphone.
 *
 * Depuis Android 8 (le Smart), `startService` lève `IllegalStateException: Not allowed to start
 * service … app is in background` dès que l'appli n'est pas au premier plan. Sur le Connect
 * (Android 6) l'appel est légal et le reste : la branche `< 26` garde donc **exactement** le
 * comportement d'origine, octet pour octet sur le fil comme à l'écran.
 *
 * `startForegroundService` n'est pas gratuit : le système exige un `startForeground` dans les
 * cinq secondes, donc une notification permanente — sur un robot dont la barre de notification
 * n'est pas visible, ce serait un coût à peser. Ici il n'y en a aucun : [app.toque.machine.MachineService]
 * **est déjà** un service de premier plan, il appelle `startForeground` dès `onCreate` (la
 * cuisson ne doit jamais être interrompue par le système) et sa notification existe déjà. On ne
 * fait que nommer au système ce que le service fait depuis toujours.
 *
 * À n'utiliser donc **que** pour un service qui appelle `startForeground` dans son `onCreate` :
 * appelée sur un service ordinaire, Android 8 tue le processus avec un ANR au bout de cinq
 * secondes, ce qui est pire que l'exception qu'on corrige.
 */
fun Context.startForegroundServiceSafely(intent: Intent) {
    if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
}
