# API web de Toque (appli téléphone)

**État** : cette API n'est aujourd'hui implémentée que dans le simulateur Node ; le serveur Kotlin du robot est en
cours d'écriture (étape 1 : lecture seule, étape 2 : commandes) et les protections de `docs/SECURITE.md` devront y être reprises.

Cible : le robot sert l'appli web (`app/src/main/assets/web`) et cette API sur le réseau de la maison.
`tools/web-dev/robot-simule.js` implémente la même API avec une machine virtuelle, pour développer
sans le robot :

```
node tools/web-dev/robot-simule.js            # http://<IP du PC>:8090, code d'appairage dans le terminal
```

La logique de cuisson autonome de référence est dans `tools/web-dev/autonomie.js` (à porter en Kotlin
dans `core/`, avec tests).

## Lecture (sans appairage ; `GET /api/notes`, `/api/history`, `/api/reminders` exigent l'appairage)

| Requête | Réponse |
|---|---|
| `GET /api/info` | `{name, robot, version, recipes, simulator?}` |
| `GET /api/recipes` | `{recipes: [{id, title, theme, cuisine, plat, minutes, servings, difficulty, source, image, stops, tags, ing, favorite?}]}` : liste allégée, `favorite` présent seulement s'il est vrai ; les mots-clés de recherche sont recalculés sur le téléphone à partir de `ing` |
| `GET /api/recipes/{id}` | fiche complète : idem + `ingredients`, `steps[]` (chaque étape a `stop` : `add`, `hand`, `auto`, `end` ; `needsReview: true` si son réglage a été importé et pas encore vérifié), `hotBlend` |
| `GET /api/news` | nouveautés Lidl : `{news: [{id, seen}], days: 30, max: 12}`. `seen` est la date de première vue sur ce robot, en ms. La synchro de nuit la note quand elle reçoit une recette absente de l'index et du catalogue. La liste va de la plus récente à la plus ancienne, sur 30 jours, et ne garde que les recettes encore au catalogue. Elle n'est pas filtrée par le profil : le téléphone applique son régime et en montre `max` au plus. La première synchro après la mise en place, ou celle qui remplit un catalogue vide, ne marque rien. |
| `GET /api/events` | flux SSE : l'état (même forme que `/api/state`) poussé à chaque changement |
| `GET /api/image/{id}` | vignette WebP 360 px ; `?s=l` : grande photo 1080 px (fichiers locaux, cache immuable) |
| `GET /api/state` | `{machine: {ready, lidOpen, bowl, weightG, tempC, speed, reverse, message}, run: null \| {...}}` |

`run.phase` : `countdown` (reprise dans `countdown` s), `cooking`, `add` (ajout attendu, `add` = pesée
`{label, grams, startWeight}`), `hand` (action à faire), `timer`, `paused`, `done` (`finish` = étapes
de fin), `stopped`. Autres champs : `step`, `steps`, `text`, `setting`, `remainingMs`, `stepMs`,
`nextStop {text, inMs}`, `next`, `lidCycled`, `message`.

## Pilotage (téléphone appairé : `Authorization: Bearer <token>`)

| Requête | Effet |
|---|---|
| `POST /api/pair {code, device}` | code à 6 chiffres affiché sur le robot quand l'appairage y est ouvert → `{token}` ; 403 si code faux ou appairage fermé, 429 « réessaie dans N s » après 3 échecs. Le code affiché ne change pas sur des échecs. Les échecs sont suivis par adresse IPv4, ou par préfixe /64 en IPv6. Au-delà de 100 codes faux pendant une ouverture (toutes adresses confondues), la fenêtre **ralentit** (un code jugé toutes les 3 s au plus, 429 sinon) ; à 150 elle se ferme, et seul l'écran du robot la rouvre |
| `POST /api/cook {id, hotBlendOk, scale?}` | `scale` : proportions (0,25 à 4) ; les pesées suivent, refus si le bol déborde |
| `POST /api/cook {id, hotBlendOk, reviewOk?, reviewed?}` | lance la recette ; refusé (409) si le bol est absent, si le couvercle est ouvert (première étape enchaînée) ou si le mixage chaud n'est pas autorisé. Réglages importés (`needsReview`) : le robot retient, **par recette**, ceux déjà vérifiés (clé : id + empreinte du réglage, voir plus bas). S'il en reste, refus 409 `{error: "Vérifie les réglages importés de cette recette avant de la lancer.", review: [{step, text, setting, print}]}` : c'est la liste, calculée par le robot, à montrer. L'appli la montre, fait cocher « J'ai vérifié ces réglages », puis renvoie `reviewOk: true` et `reviewed: [print…]`. Le robot accepte seulement si chaque réglage de SA liste y figure, et n'enregistre que ceux-là (une empreinte en trop est ignorée). Les lancements suivants de la recette partent sans confirmation, tant que ces réglages ne changent pas. Une reprise (`at`) suit la même règle. |
| `POST /api/reviews/forget {id}` · `{all: true}` | « Revérifier les réglages » : efface les vérifications d'une recette (`{ok, forgotten}`), ou de toutes (`{ok, recipes: N}`) ; les réglages importés seront redemandés au prochain lancement. 400 sans `id` ni `all`. |
| `POST /api/recipes {recipe: {id?, title, servings, totalMinutes, ingredients, steps: [{text, machine?, weigh?, needsReview?, reviewed?}], tags?, notes?}}` | crée ou remplace une recette perso (`user-…`), avec les limites de sécurité. `needsReview: true` : le réglage vient d'un import et reste à vérifier. `reviewed: true` : l'utilisateur l'a validé ou modifié, et la marque tombe. Sans l'un ni l'autre, une étape garde la marque d'un réglage identique de la version précédente : un simple ré-enregistrement ne retire jamais une marque (`core/.../recipes/ReviewMarks.kt`). |
| `POST /api/control {action}` | `pause`, `resume`, `stop`, `added` (« c'est ajouté / fait »), `wait` (annule une reprise), `timer {minutes}`, `clear` |
| `POST /api/favorite {id, on}` | favori |
| `POST /api/manual {program, seconds, speed, tempC, reverse, accessory, pulses, label, hotBlendOk}` | mode manuel : une commande = une étape lancée par le même moteur (mêmes contrôles et limites) |
| `GET /api/notes` | notes, commentaires et historique `{notes: {id: {rating, note, made[]}}}` |
| `GET /api/history` | historique des cuissons, le plus récent d'abord `{history: [{id, title, start, end, maxC, steps, outcome}]}` (300 au plus ; `outcome` : terminée, arrêtée, interrompue) |
| `GET /api/reminders` · `POST /api/reminders {reminders: [{at, title, text, group, recipeId}]}` · `POST /api/reminders/delete {id | group}` | rappels « Prêt pour » gardés par le robot, envoyés par ntfy : entre 30 s et 24 h, 20 au plus, 30 alertes/h au plus ; seuls les rappels pas encore envoyés s'effacent |
| `POST /api/warm {minutes}` | maintien au chaud à distance : réglage fixé par le robot (60 °C, vitesse 1 sens inverse), 5 à 60 min ; refusé si bol absent, couvercle ouvert, bol vide (< 150 g) ou cuisson en cours |
| `POST /api/notes {id, rating?, note?, made?}` | note 0–5, commentaire, « je l'ai faite » (une recette menée au bout par le robot est ajoutée seule) |
| `POST /api/tare` | remet la balance à zéro (`machine.tareG`) |
| `POST /api/sleep` | éteint l'écran du robot (touche marche d'Android, par root ; son bouton rotatif le rallume) ; 409 pendant un programme, une pause ou une recette en cours ; sans effet si l'écran est déjà éteint (`already: true`) |

## Mise à jour depuis le PC (appareil appairé)

Le navigateur du PC s'appaire comme un téléphone (code à 6 chiffres), puis envoie l'APK compilé sur le PC
(appli web : Réglages › Mise à jour). Rien ne s'installe sans un appui sur **l'écran du robot**. Détails et limites :
[SECURITE.md](SECURITE.md), « Envoi d'une mise à jour depuis le PC ».

| Requête | Effet |
|---|---|
| `POST /api/update` | corps **brut** = le fichier `.apk` (pas de multipart), `Content-Type: application/vnd.android.package-archive`, `Content-Length` obligatoire, 64 Mo au plus. Écrit directement dans un fichier du cache de l'appli, puis vérifié sur le robot. Connexion fermée après la réponse. |
| `GET /api/update` | état de l'envoi (voir ci-dessous) |

Réponses de `POST /api/update` :

| Code | Cas |
|---|---|
| 202 | reçu et vérifié : état `waiting` (corps = état) |
| 400 | longueur illisible ou nulle, envoi incomplet (client parti) |
| 401 | appareil non appairé (rien n'est lu) |
| 408 | envoi trop lent : 15 s sans données, ou délai total dépassé (30 s + 1 s par 256 Ko) |
| 409 | un envoi est déjà en réception, en attente de confirmation ou en installation : le second est **refusé**, jamais substitué |
| 411 | pas de `Content-Length` (envoi « chunked ») |
| 413 | plus de 64 Mo (refusé avant de lire le corps) |
| 415 | autre type que `application/vnd.android.package-archive` |
| 422 | refusé par les vérifications : pas un APK lisible, archive refusée (plus de 5 000 entrées, ZIP64, tailles fausses, plus de 256 Mo décompressés, vérification de plus de 60 s), autre paquet que `app.toque`, autre certificat de signature, `versionCode` pas plus grand, vérification impossible ; `{error, state: "refused", reason}` |
| 429 | limites de débit habituelles (900 requêtes, 90 commandes par minute et par appareil) |
| 507 | pas assez de place sur la tablette (32 Mo laissés libres) |

État (`GET /api/update`, aussi rendu par le `POST` réussi) :

| `state` | Champs |
|---|---|
| `idle` | rien en cours (aussi après un redémarrage de Bae : un envoi n'y survit jamais) |
| `receiving` | `device` : un envoi est en cours de réception |
| `waiting` | `id`, `version`, `versionCode`, `installed`, `installedCode`, `size` (octets), `sha256`, `device`, `expiresInMs` : fenêtre affichée sur le robot, **5 min** pour répondre |
| `installing` | mêmes champs sans `expiresInMs` : « Installer » touché sur le robot, Bae va redémarrer |
| `refused` | `device`, `reason` : vérification ratée, « Refuser » touché sur le robot, ou échec de l'installation |
| `expired` | `device`, `reason` : pas de réponse sur le robot dans les 5 min, ou réception/vérification restée bloquée au-delà de son échéance ; fichier effacé |

Après l'installation, Bae redémarre : l'appli web se reconnecte seule (flux SSE) et compare `GET /api/info` → `version`
à la version envoyée. Simulateur : pas d'installation ; la fenêtre du robot se simule par
`POST /api/sim {action: "update", answer: "install" | "refuse"}`.

Simulateur, nouveautés : il n'y a pas de synchro. `POST /api/sim {action: "news", id, days}` fait « arriver » une recette il y a `days`
jours.

## Règles de reprise automatique

- Le robot ne reprend jamais couvercle ouvert ni bol absent ; il passe en pause si le couvercle s'ouvre en cuisson.
- Ajout pesé : poids atteint (95 %) **et** couvercle refermé. Ajout non pesé : couvercle ouvert puis refermé, ou `added`.
- Toute reprise passe par un décompte de 5 s avec bip, annulable (`wait`).
- Mixage d'un contenu à 60 °C ou plus : accord donné une fois au lancement (`hotBlendOk`), sinon pause.
- Réglages importés pas encore vérifiés (`needsReview`) : accord donné au premier lancement (`reviewOk` + `reviewed`),
  après les avoir montrés, puis retenu pour la recette (`files/reglages-verifies.json`, 400 recettes au plus). Empreinte
  d'un réglage : `programme/secondes/vitesse/°C/inverse(0|1)/accessoire/impulsions`, par exemple `manuel/600/1/100/0/blade/0`.
  L'index de l'étape n'en fait pas partie : une étape déplacée garde sa vérification, un réglage modifié (synchro,
  « Modifier ») redevient à vérifier. Le mode manuel (`/api/manual`) n'est pas concerné.
- Turbo : jamais automatique (étape `hand`).
- Toutes les limites de `core/.../machine/Safety.kt` restent appliquées par `MachineController`.

Exigences de fluidité (cibles chiffrées) : voir [FLUIDITE.md](FLUIDITE.md).

Préparation du robot (pas de mise à jour Lidl, pilotage Wi-Fi) : voir [ROBOT-PREPARATION.md](ROBOT-PREPARATION.md).

Sécurité (protections, risques restants, tests) : voir [SECURITE.md](SECURITE.md).

## Journal du robot (22/11/2026)

Même format que `Logbook.kt` : une entrée par ligne, `AAAA-MM-JJ HH:mm:ss.SSS N [tag] message` (N = `I` info, `A` attention, `E` erreur ;
une ligne qui commence par une tabulation prolonge l'entrée précédente). Purge automatique : entrées plus vieilles que la durée
choisie (1 à 90 jours, 7 par défaut), plafond de taille. Toutes les routes exigent un téléphone appairé.

| Route | Rôle |
|---|---|
| `GET /api/logs?min=I\|A\|E&q=texte&max=300` | entrées les plus récentes d'abord : `{ entries:[{time,level,tag,msg}], counts:{I,A,E}, total, days, sizeKB }` |
| `GET /api/logs/export` | tout le journal en `text/plain`, `Content-Disposition: attachment; filename="journal-robot-AAAA-MM-JJ-HHmm.txt"` |
| `POST /api/logs/settings {days}` | durée de conservation, 1 à 90 jours (400 sinon) |
| `POST /api/logs/clear` | efface le journal (l'effacement lui-même est noté) |
| `POST /api/logs {level:"E"\|"A", msg, where}` | erreur JavaScript remontée par le téléphone (20/min par appareil) |

Ce qui est noté : chaque commande (et son refus avec la raison), l'appairage, le démarrage et la fin de chaque programme, chaque étape,
chaque arrêt, couvercle et bol, et les incohérences (moteur ou chauffe sans programme, moteur couvercle ouvert ou sans bol,
surchauffe, capteurs muets, trames invalides, poids au-delà du bol). Sur le robot : `MachineService.logCommand`, `SnapshotWatcher`,
écran Réglages > Journal (`LogScreen`, export dans `Android/data/app.toque/files/`). À brancher sur le futur serveur Kotlin.
