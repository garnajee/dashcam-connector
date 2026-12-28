# Fonctionnalités

Les opérations ci-dessous passent par le réseau de la caméra. Dashcam Connector n’utilise aucun compte Baseus pour les exécuter.

## Catalogue

**Charger les fichiers** interroge le stockage de la caméra. Chaque ligne affiche le nom et, si disponibles, la date et la taille. Les filtres servent à sélectionner un canal et la catégorie Normal, Événement ou Photo. V2 Mini récupère des pages et démarre sur la vidéo normale du canal avant. V2 Pro charge le catalogue annoncé par la caméra, avec les vues avant, arrière et habitacle si la caméra les fournit. La VD1 Pro 4K prend en charge les canaux avant et arrière et reconnaît les catégories à partir des dossiers du catalogue.

## Visionner ou télécharger un fichier

Touchez une vidéo et choisissez **Visionner** pour démarrer la lecture depuis la caméra. Vous pouvez avancer ou reculer quand le format et le serveur HTTP le permettent. Pour créer une copie, choisissez **Télécharger**. Le fichier terminé apparaît dans **Téléchargements / Dashcam Connector**. **Ouvrir** le confie à un lecteur Android compatible.

Le transfert est progressif et annulable. Une interruption peut être récupérée par plage HTTP si la caméra fournit un identifiant fort qui confirme que les octets reçus appartiennent toujours au même enregistrement. En cas d’échec définitif, la destination incomplète est nettoyée. La liaison Wi-Fi et le firmware déterminent le débit réel.

## Direct, photo et réglages caméra

**Vue en direct** ouvre le lecteur RTSP intégré. Sur VD1 Pro et V2 Pro, le lecteur utilise l’adresse annoncée par la caméra. Sur V2 Mini, il utilise le canal choisi dans le filtre et le mode de lecture indiqué par le micrologiciel. Le direct V2 Mini est disponible dans les modes où les canaux disposent d’URL distinctes.

**Photo** demande une capture que la caméra enregistre. **Réglages de la caméra** sur VD1 Pro et V2 Pro permet de modifier la résolution, la durée des clips et le microphone parmi les options renvoyées par le micrologiciel. Le mot de passe du point d’accès se règle dans les trois profils. [Procédure Wi-Fi et mot de passe](Connexion-Wi-Fi.md)

## Vidéos d’événement et conservation

Le filtre **Événement** affiche les fichiers que la caméra classe dans cette catégorie. Le manuel V2 Mini documente un bouton physique qui verrouille le clip en cours. L’écriture d’un dossier protégé depuis l’app et le verrouillage d’une ancienne vidéo par commande Wi-Fi restent à établir. Pour sortir une vidéo de la boucle de la caméra, téléchargez-la sur le téléphone. [Manuel V2 Mini, commandes physiques](https://device.report/m/ddbd996176d37bddfe6d5027fc1a522f1aadca2209fc67e7f2c02a4737fb8758.pdf#page=5)

## Réglages de l’application et langues

- **Modèle** sélectionne le profil VD1 Pro 4K, V2 Pro ou V2 Mini.
- **Adresse** accepte un nom d’hôte, une adresse IP ou `hôte:port`. Laissez le champ vide pour utiliser l’adresse du profil.
- **Délai réseau** règle le temps d’attente d’une opération, de 1 à 60 secondes.
- **Langue** propose le réglage du système, le français (France) et l’anglais (États-Unis). L’anglais sert de repli quand aucune des langues du téléphone n’est prise en charge.

Les traductions sont livrées en `app/src/main/assets/locales/fr-FR.json` et `en-US.json`. Les libellés des dialogues système suivent les réglages d’Android. La couverture des autres fonctions matérielles dépend des commandes confirmées par modèle et micrologiciel.

[Accueil](Home.md) · [Connexion Wi-Fi](Connexion-Wi-Fi.md)
