# Installer Bae sur le Monsieur Cuisine **Smart** (SKMS 1200 A1)

> **Ce document décrit un autre robot que [INSTALLATION.fr.md](INSTALLATION.fr.md).**
> Celui-là est le **Connect** SKMC 1200 (MT6580, Android 6). Celui-ci est le **Smart** SKMS 1200 A1
> (MT8167, Android 8.1). **Aucune adresse, aucun fichier scatter, aucune somme de contrôle de la
> procédure Connect ne s'applique au Smart**, et réciproquement. L'assistant
> `tools/setup/toque-setup.ps1` est réservé au Connect : il refuse un Smart et renvoie ici.

## Avant de commencer : lisez ces trois points

1. **Il n'y a pas de retour arrière vérifié.** La procédure Connect commence par une sauvegarde des
   partitions `boot` et `recovery`, et l'assistant sait les réécrire (`-Step restore`). **Rien
   d'équivalent n'a été validé sur le Smart** : aucune sauvegarde de partition n'a été relue puis
   réécrite avec succès sur ce modèle, et le firmware d'usine n'est pas publié. Si le root casse le
   démarrage, remettre le robot dans son état d'origine est un **point ouvert, non résolu**. Ne
   commencez que si vous acceptez ce risque.
2. **Ça annule la garantie** et une erreur peut rendre la tablette du robot inutilisable.
3. **La température est peu fiable sur le Smart** — voir la section « Ce qui change dans Bae », à
   lire avant le premier essai : le comportement de l'appli n'est pas le même que sur le Connect.

## Ce qui a réellement été fait (robot de référence)

Le root a été mené **avec succès** sur un vrai SKMS 1200 A1 (firmware base 3090), et Bae y pilote la
base moteur. Ce qui suit est le relevé de ce qui a marché, pas une recette générale : les points que
ce relevé ne couvre pas sont signalés « **non vérifié** » et ne doivent pas être comblés par
analogie avec le Connect.

### Ce que le Smart a et que le Connect n'a pas

- Un **déverrouillage du chargeur d'amorçage depuis Android** : *Options pour les développeurs ›
  « Autoriser le déverrouillage du chargeur d'amorçage » (OEM unlock)*. Sur le Connect il faut
  passer par le mode BROM et SP Flash Tool ; **sur le Smart, le déverrouillage part de là**.
- Écran **1280 × 800, paysage, densité 160** (le Connect est en 1024 × 600).
- Android **8.1**, donc Magisk récent (**31.1** utilisé) et `cmd package`.

### Ce que le Smart n'a pas

- **Pas de boutons Accueil / Retour**, matériels ou logiciels. Une barre de navigation flottante
  (**`nu.nav.bar`**) a été installée pour disposer de Accueil / Retour / Récents.
- **Pas de navigateur.** Les fichiers ont été déposés sur le robot par **copie de fichiers dans
  `/sdcard`** ; pour servir des fichiers depuis le robot, **`com.MarcosDiez.shareviahttp`** a été
  utilisé.
- **Pas d'ADB par USB.** Sur ce modèle, le port USB **ne s'énumère pas** côté Android :
  **l'ADB passe uniquement par le Wi-Fi**, port **5555** (le robot de référence était à
  `192.168.1.53:5555`). Prévoyez donc le Wi-Fi du robot **avant** d'avoir besoin d'adb.

### Déroulé du root, tel qu'il s'est passé

1. **Déverrouiller le chargeur d'amorçage** depuis *Options pour les développeurs › Autoriser le
   déverrouillage du chargeur d'amorçage*, puis effectuer le déverrouillage. ⚠️ Le
   déverrouillage d'un chargeur d'amorçage Android efface normalement les données utilisateur ; ce
   qu'il a fait exactement sur ce robot n'a pas été relevé — attendez-vous à l'effacement.
2. **Patcher l'image de démarrage avec Magisk 31.1, sur le robot lui-même** (appli Magisk ›
   *Installer › Sélectionner et patcher un fichier*), et non sur le PC comme pour le Connect. Le
   fichier produit par ce robot s'appelait **`magisk_patched-31100_ZrRLY.img`** (le suffixe est
   aléatoire : le vôtre différera). Les fichiers d'entrée/sortie transitent par `/sdcard`.
3. **Écrire l'image patchée**, puis redémarrer. Le robot démarre rooté ; `su` répond `uid=0`.

> **Non vérifié / point ouvert — l'étape d'écriture (3).** Le relevé de ce robot ne conserve pas de
> trace exploitable de l'outil exact et de la cible exacte employés pour écrire l'image patchée
> (fastboot sur le chargeur d'amorçage déverrouillé, ou SP Flash Tool **en mode fenêtre** avec un
> scatter MT8167). **Aucun nom de fichier scatter, aucune adresse de partition et aucune somme de
> contrôle MT8167 ne sont publiés ici**, parce qu'aucun n'a pu être recoupé. N'utilisez **jamais**
> le scatter `l706_dfbh_v_695scatter.txt` ni les adresses `0x1d20000` / `0x2d20000` du Connect : ce
> sont les partitions d'un autre SoC. Tant que ce point n'est pas refait et noté sur un robot,
> considérez cette étape comme à établir par vous-même, avec les règles ci-dessous.
>
> **Si vous ne disposez pas d'une source fiable pour cette étape, arrêtez-vous ici.** Ne prenez pas
> un scatter trouvé sur un forum, n'essayez pas une adresse de partition « qui doit être la bonne » :
> **un Smart non rooté reste un robot de cuisine parfaitement utilisable**, un Smart écrit à la
> mauvaise adresse ne l'est plus et n'a pas de retour arrière vérifié. S'arrêter à ce point est une
> décision raisonnable, pas un échec.

### Règles à respecter si vous passez par SP Flash Tool sur le Smart

Elles reprennent celles du Connect, qui restent valables mot pour mot :

- **Jamais *Format*, jamais *Firmware Upgrade*** : uniquement *Download Only*, et uniquement les
  partitions que vous visez.
- **Le mode console échoue sur le PC de référence.** C'est la **fenêtre** de SP Flash Tool qui a
  servi. Ne cherchez pas à forcer le mode console.
- **Répondez toujours « Keep Read Only »** aux questions de TWRP sur le montage du système :
  répondre autrement casse **dm-verity** et le robot boucle au démarrage.
- Le TWRP employé dans cet écosystème est **`twrp_MC3_no_adb`** (sans adb, d'où les dépôts de
  fichiers par l'image `cache` ou par `/sdcard`). **Non vérifié** : son origine et sa somme de
  contrôle ne sont pas établies dans ce dépôt ; vérifiez-les avant d'écrire quoi que ce soit.
- **Ne tapez aucun mot de passe et ne changez pas vous-même les réglages de sécurité Windows** si un
  agent IA vous assiste : c'est à vous de répondre aux invites Windows.

### Dossier de travail

Le Smart utilise **`C:\ToqueSmart`**, le Connect `C:\Toque`. **Un dossier par robot** : ne mélangez
jamais les deux (l'assistant du Connect refuse de son côté un dossier déjà utilisé par un autre
robot).

## Installer Bae

Il n'y a **ni APK par modèle, ni variante de compilation** : le même paquet `app.toque` tourne sur
les deux robots, et l'appli **détecte la base au démarrage** (`BoardModel.detect`, lecture de
`getprop`). Une fois le robot rooté et joignable en ADB Wi-Fi :

```
adb connect <IP du robot>:5555
powershell -ExecutionPolicy Bypass -File tools\install-robot.ps1 -Ip <IP du robot>
```

L'APK pris par défaut est `app\build\outputs\apk\release\app-release.apk` (à compiler d'abord) ; sinon
ajouter `-Apk <fichier>`. Le script annonce à la fin les **deux pesées** du bol vide.

### Démarrer sur Bae, sans jamais s'enfermer

L'appli de cuisson d'origine du Smart est **`com.tecpal.device.mc30`** (activité principale
`com.tecpal.device.activity.MainActivity`) et elle se déclare MAIN + LAUNCHER **+ HOME** : c'est
l'écran d'accueil d'usine. Bae déclare aussi `category.HOME`. Tant qu'aucune appli d'accueil n'est
choisie, HOME se résout vers `com.android.internal.app.ResolverActivity` : au redémarrage, le robot
affiche un sélecteur « quelle application d'accueil ? ». Ce robot accepte
`cmd package set-home-activity [--user USER_ID] TARGET-COMPONENT`, qui désigne l'accueil et permet
d'en changer dans les deux sens.

**Ce que fait l'installation.** `tools\install-robot.ps1` ne désigne **pas** Bae comme accueil. Il
se contente, si le robot en était resté au sélecteur, de remettre l'accueil sur l'**appli
d'origine** : le robot redémarre comme avant, sans question. Bae s'ouvre quand même quelques
secondes après le démarrage (son `BootReceiver`), comme sur le Connect.

**Comment Bae devient l'accueil.** Dans Bae : *Réglages › Avancé › Démarrage › « Ouvrir Bae Cuisine
au démarrage du robot »*. Le réglage est là, et pas dans le script du PC, pour une raison simple :
une appli d'accueil qui ne démarre pas, sur un robot **sans aucun bouton matériel**, laisse un écran
dont on ne sort plus. On ne désigne donc Bae qu'après l'avoir vue tourner, depuis Bae elle-même. Le
réglage **relit** l'accueil après l'avoir écrit : une commande muette ne vaut pas une réussite. La
même rubrique permet de rendre l'accueil à l'appli d'origine.

**Le filet anti-enfermement.** Quand Bae devient l'accueil, `tools/robot/set-home.sh` installe
`/data/adb/service.d/bae-home.sh`, un script de démarrage Magisk **indépendant de Bae** qui :

1. s'assure qu'ADB est joignable en Wi-Fi sur le port 5555 (le seul chemin de retour dans un robot
   coincé sur une appli plein écran) ;
2. attend que Bae écrive `/data/data/app.toque/files/bae-alive`, ce qu'elle ne fait **qu'une fois
   son écran affiché** ;
3. au bout de deux minutes sans ce témoin, **demande à Android qui est à l'écran**
   (`dumpsys activity activities`, ligne `mResumedActivity`). Si c'est Bae, elle va bien et rien
   n'est rendu : le témoin n'est écrit qu'une fois, depuis `onResume`, et le filet l'a effacé juste
   avant que Bae reprenne peut-être la main — sans cette vérification, un robot qui marche se
   verrait rendre l'accueil pour rien. C'est aussi ce qui distingue un démarrage **lent** (premier
   démarrage après une mise à jour, dexopt) d'un démarrage **cassé** ;
4. seulement si Bae n'a ni témoin ni écran, **rend l'accueil à l'appli d'origine** et la lance. Le
   robot redevient utilisable tout seul. Trace dans `/data/local/tmp/bae-home.log`.

> ⚠️ **Ce que le filet ne rattrape pas, et c'est voulu :** une Bae **affichée mais qui ne répond
> plus**. Au point 3, Android répond que Bae est bien l'activité à l'écran, et le filet conclut
> qu'elle va bien — c'est exactement ce qui distingue un démarrage lent d'un démarrage cassé, et on
> ne veut pas rendre l'accueil pour rien. Un écran figé sur Bae n'est donc **pas** secouru tout
> seul : gardez la manœuvre ADB sous la main.
>
> ```
> adb connect <IP du robot>:5555
> adb shell "su -c 'cmd package set-home-activity com.tecpal.device.mc30'"
> adb reboot
> ```

Le filet **reste en place** une fois déclenché : il n'est retiré que par
*Démarrage › « Démarrer sur l'appli de cuisson d'origine »* ou par `restore.sh`.

Le script `set-home.sh` **voyage dans l'APK** (donc signé avec elle) et Bae le recopie dans son
dossier privé `/data/data/app.toque/files` avant de le lancer en root. Il n'est jamais exécuté depuis
un chemin fixe de `/data/local/tmp`, qui appartient à l'utilisateur `shell` et où un fichier peut être
remplacé d'avance par un lien symbolique — leçon déjà écrite dans
`core/src/main/kotlin/app/toque/core/update/RootInstall.kt`, et d'autant plus vraie que le filet
laisse ADB joignable en Wi-Fi. (La copie poussée dans `/data/local/tmp` par `install-robot.ps1` ne
sert qu'au PC, qui est déjà `shell` lui-même.)

Le réglage dans Bae **n'annonce une réussite que si les trois conditions sont constatées** : le
script a rendu un code de succès, l'accueil relu est bien Bae, **et** le filet est réellement là. « Là »
ne veut pas dire « le fichier existe » : les deux côtés cherchent dans `bae-home.sh` une ligne témoin
(`mResumedActivity`) que seul un filet complet contient — un fichier vide ou tronqué (`/data` plein,
écriture interrompue) se présenterait sinon comme un filet et ne rattraperait rien. Cette ligne étant
celle qui distingue une Bae lente d'une Bae cassée, la trouver prouve aussi que le filet installé est
la version courante du script. S'il manque, Bae rend l'accueil elle-même et le dit. Un message vert au-dessus d'un robot sans filet
serait pire qu'une erreur : son propriétaire arrêterait de chercher.

Si le filet lui-même ne suffisait pas, la manœuvre de secours depuis un PC du même Wi-Fi :

```
adb connect <IP du robot>:5555
adb shell "su -c 'cmd package set-home-activity com.tecpal.device.mc30/com.tecpal.device.activity.MainActivity'"
adb reboot
```

L'appli d'origine n'est **jamais** désactivée ni désinstallée pour arriver à ce résultat : elle reste
le filet de sécurité et la seule appli de cuisson d'un robot non rooté.

### Garder Android sous la main

- **Réglages Android en deux gestes** : dans Bae, *Réglages*, puis la ligne **Android** de la liste
  de gauche — elle ouvre directement les réglages Android. Elle passe par `openAndroidSettings`, qui
  **refuse d'ouvrir** tant que le bouton flottant « Retour à Bae Cuisine » ne peut pas être affiché :
  ce raccourci ne peut donc pas devenir lui-même une façon de rester bloqué hors de Bae.
- **Accueil / Retour / Récents** viennent de la barre de navigation flottante **`nu.nav.bar`**
  installée sur ce robot. Sans elle ou son équivalent, ce robot n'a **aucun** bouton : ne la
  désinstallez pas.

### Revenir à l'appli d'origine (sans toucher aux partitions)

Ça, ça marche sur le Smart : *Réglages › Outils › Revenir à l'appli d'origine* dans Bae, ou depuis le
PC `powershell -ExecutionPolicy Bypass -File tools\restore-robot.ps1 -Ip <IP du robot> -Uninstall`
(`-Ip` est indispensable : l'USB ne s'énumère pas). Le script demande son modèle au robot et
réactive le service moteur de **l'appli d'origine de ce robot-là** (`com.tecpal.device.mc30` sur un
Smart, `de.silpion.mc2` sur un Connect) ; si le robot ne répond pas ou répond de façon ambiguë, il
**refuse et ne change rien**, plutôt que de réactiver la mauvaise appli et de laisser le robot
incapable de cuire.

Le retour rend aussi l'**écran d'accueil** à l'appli d'origine, et il le fait **avant** de désactiver
Bae : désactiver une appli qui est encore l'accueil, sur un robot sans bouton, c'est un démarrage sans
écran d'accueil du tout. Si l'accueil ne peut pas être rendu, `restore.sh` **laisse Bae active** et
s'arrête en le disant, plutôt que de finir le travail à moitié.

**Ce n'est pas un dérootage** : le root et ce qui a été écrit dans les partitions restent en place —
voir l'avertissement 1 en tête de page.

## Premier démarrage sur le Smart : pesez le bol vide

**C'est une étape obligatoire, pas une option.** La balance du Smart pèse le bol **avec** son
contenu (environ 2 150 g à vide), là où celle du Connect est déjà tarée par sa carte. Bae ne devine
pas le poids du bol : tant qu'il ne lui a pas été donné, elle annonce le poids comme **inconnu**
plutôt que de faire passer un bol plein pour un bol vide.

Elle pèse aussi **le couvercle et son bouchon** : relevé le 24/12/2026 sur un SKMS 1200 A1, le bol
seul fait 1 475 g, couvercle posé 2 070 g, bouchon compris ≈ 2 105 g, et le verrouillage ajoute encore
15 g — soit près de **640 g de matériel**. Or le robot **ne chauffe que couvercle posé** : une seule
référence, relevée couvercle retiré, laisserait Bae croire qu'un bol vide couvert contient 640 g, et
la protection anti-chauffe à vide serait muette dans la seule configuration où une chauffe existe.

**La pesée se fait donc dans les deux configurations, l'une après l'autre**, moteur arrêté, bol vide,
propre et sec, posé sur le robot :

> **Robot › Entretien › « Peser le bol vide »**
>
> 1. **couvercle retiré** — c'est le bol seul ;
> 2. puis **couvercle posé et verrouillé, bouchon compris** — c'est la position dans laquelle le robot
>    chauffe. Bae enchaîne la seconde pesée tout de suite après la première ; ne vous arrêtez pas à la
>    première, sans quoi la balance reste à « — » dès que le couvercle est en place.

Ne touchez ni le bol ni l'écran pendant chaque pesée (les jauges sont sous le robot). Aucun poids de
matériel n'est écrit dans l'application : les deux références se mesurent, sur chaque machine.

Tant que ce n'est pas fait, et c'est voulu :

- la balance affiche **« — »** au lieu d'un poids ;
- l'appli téléphone **refuse le maintien au chaud** (« Poids inconnu : sur le robot, Robot ›
  Entretien › “Peser le bol vide”, puis réessaie ») — c'est la protection anti-chauffe à vide ;
- l'alerte de surcharge du bol reste **muette** ;
- la seconde pesée manquante donne le même résultat **dès que le couvercle est posé** : poids « — »,
  maintien au chaud refusé, protection anti-chauffe à vide silencieuse (inconnu, jamais faux).

Un **ajout pesé**, lui, continue de fonctionner : sa progression est un écart entre deux lectures, que
le décalage du bol ne fausse pas. La page téléphone explique désormais le « — » de la balance au lieu
de le laisser passer pour une panne.

À refaire **en entier** (les deux pesées) si vous changez de bol ou de couvercle : repeser le bol seul
remet la seconde référence à mesurer, les deux se comparant au même zéro de la carte.

À refaire si vous changez de bol, et après toute remise à zéro de la balance par la carte elle-même
(Bae ne conserve d'un allumage à l'autre que la référence **mesurée** par cette étape).

## Ce qui change dans Bae sur le Smart

À lire **avant** le premier essai : le comportement n'est pas celui du Connect.

- **Le poids du bol vide doit être relevé une fois** : voir la section ci-dessus. Sans lui, pas de
  balance, pas de maintien au chaud depuis le téléphone, pas d'alerte de surcharge.
- **La température mesurée n'est pas fiable.** La base Smart renvoie **0 °C quand elle ne chauffe
  pas**, que le bol soit froid ou brûlant ; après une chauffe elle garde le dernier chiffre publié
  jusqu'au retrait du bol. Bae ne prend donc jamais « 0 °C » pour « froid » : elle **présume que le
  contenu peut être chaud**, dès le lancement, après toute chauffe et à chaque reprise de la liaison
  avec la base (une base muette plus de 1,5 s compte comme une reprise). Conséquences, et c'est voulu :
  - **mixer à la vitesse ≥ 4 demande une confirmation** ;
  - **le Turbo demande une confirmation**, et « **Turbo quand même** » ne lance rien : le doigt a
    quitté le bouton pour répondre, et un Turbo lancé alors ne s'arrêterait pas au relâchement.
    L'accord vaut pour le **prochain** appui maintenu sur Turbo, dans les 30 s (« Accord noté :
    maintiens de nouveau Turbo pour le lancer. ») ;
  - une température **mesurée** de 60 °C ou plus refuse le Turbo sans rien demander : là, un chiffre
    parle, pas une présomption.
- **Une seule chose lève la présomption : vous**, sur l'écran du robot — **Robot › Entretien ›
  « Le bol n'est pas chaud »**. Videz d'abord le contenu chaud, puis déclarez-le. La déclaration vaut
  jusqu'à la chauffe suivante ; elle est **refusée pendant une chauffe** (arrêtez-la d'abord) et
  **tant que la base annonce encore 60 °C ou plus** (videz le bol, puis déclarez de nouveau).
  ⚠️ **Retirer le bol ne lève plus rien**, et la balance non plus. La règle d'avant concluait du
  retrait que le contenu était parti, et comparait le poids au retour pour déjouer « soulever le bol
  plein et le reposer ». Mesuré sur le robot de référence le 28/12 : bol immobile, couvercle fermé,
  personne n'y touchant, le brut de la balance éparpille sur **345 g** d'une trame à l'autre, avec
  des sorties à 6 890 g et à −2 170 g. Cette comparaison ne pouvait jamais tenir : ni la sonde ni la
  balance ne savent si le bol a été vidé. Seule la personne le sait.
- **Les recettes guidées s'arrêtent à une étape chaude** tant que la présomption est armée : Bae
  affiche « Contenu chaud : appuie sur Reprendre… » et l'étape repart d'un seul appui. Cet appui
  n'autorise **que le geste de cette étape** : un mixage ou un Turbo plus loin redemande, et toute
  chauffe efface un accord donné avant elle (une suite « cuire puis mixer » redemande avant le
  mixage). Une recette contenant une étape Turbo **peut aller au bout** : elle demande l'accord à
  cette étape.
- **Balance douteuse.** Un poids net **plus de 150 g sous zéro** n'est pas pris pour un bol vide : la
  référence du bol vide ne tient plus (l'appli d'origine ou une tare a déplacé le zéro de la carte,
  ou la balance a dérivé). Le poids est alors traité comme inconnu — la protection anti-chauffe à vide
  se tait au lieu de refuser un bol plein sans issue — et une chauffe lancée **depuis le téléphone**
  est refusée (« Balance douteuse… ») : pesez de nouveau le bol vide.
- **Depuis le téléphone**, personne ne voit le bol : une chauffe à distance demande un poids connu
  d'au moins 150 g, sinon elle est refusée (« Poids inconnu… », « Chauffe à distance refusée… »).
  Depuis l'écran du robot, seules les règles du moteur s'appliquent.

> ⚠️ **Ne vous fiez jamais à la température affichée sur le Smart, ni sur le robot ni sur le
> téléphone.** La base renvoie 0 °C au repos, bol bouillant compris : il n'y a **aucune mesure** à
> afficher, et la page du téléphone montre aujourd'hui encore « Bol 0° » dans ce cas. Jugez le bol par
> ce que vous venez d'y cuire, jamais par un chiffre, avant d'ouvrir ou de vider.
- **La détection du robot doit être positive.** Bae ne conclut « Connect » que si `ro.board.platform`
  ou `ro.hardware` annonce explicitement `mt6580`. En cas de doute, **elle n'ouvre pas le port
  série** : mieux vaut une appli muette qu'un mauvais protocole sur un moteur.
- **Pas encore disponibles sur le Smart** (travaux en cours, ne comptez pas dessus) :
  - **Vapeur** est **refusée** ;
  - le cran **40 °C** est proposé **sur l'écran du robot** (Robot › Manuel › Température), mais **pas
    depuis le téléphone** : la feuille manuelle de l'appli téléphone ne connaît que la table de
    l'application, où 40 °C n'existe pas.

## Points ouverts, à retenir

| Point | État |
|---|---|
| Retour arrière (sauvegarde puis réécriture de `boot` / `recovery`) | **non vérifié** — aucun chemin de restauration validé |
| Outil et cible exacts pour écrire l'image patchée par Magisk | **non vérifié** — fastboot ou fenêtre SP Flash Tool, non recoupé |
| Scatter MT8167, adresses de partitions, sommes de contrôle | **non publiés** — n'utilisez jamais ceux du Connect |
| Origine et somme de contrôle de `twrp_MC3_no_adb` | **non vérifiées** |
| Dépôt de fichiers par l'image `cache` sous TWRP | **non vérifié** sur ce robot — `/sdcard` a suffi |
| Appli d'accueil (`set-home-activity`), filet `bae-home.sh` et retour de l'accueil par `restore.sh` | **non vérifié sur le robot** — écrits et testés hors appareil, à constater au premier essai |
| Vapeur | **non faite** — refusée sur le Smart |
| ⚠️ **Sonde de température morte : rien ne la détecte aujourd'hui sur le Smart** | **non fait** — la base annonçant 0 °C au repos, une sonde en panne et un bol froid se ressemblent. Et l'alerte de surchauffe ne prend pas le relais : elle se déclenche sur la température mesurée, donc sur la valeur même dont on soupçonne la panne — une sonde bloquée à 0 ne la franchit jamais, à aucune température. La garde de remplacement est écrite mais **inerte tant que la chauffe instrumentée n'a pas été faite** sur le robot (elle fixe la puissance de chauffe utile ; tâche 12). Ne laissez pas une chauffe sans surveillance en comptant sur une alerte de sonde |
