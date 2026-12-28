# Fonctionnalités

## Catalogue

**Charger les fichiers** interroge le stockage de la caméra. Chaque ligne affiche le nom et, si disponibles, la date et la taille. La touche Wi-Fi permet de changer de caméra et le profil dans Réglages détermine le protocole local.

Sur V2 Mini, la liste est paginée. Le bouton de filtres permet de choisir Avant ou Arrière et les catégories Normal, Événement et Photo. Les filtres initiaux sélectionnent les enregistrements normaux du canal avant. Sur V2 Pro, l’interface affiche le catalogue renvoyé par la caméra.

## Téléchargement et ouverture

Touchez un enregistrement, puis **Télécharger**. L’écran affiche la progression et propose **Annuler** pendant le transfert. Le fichier terminé apparaît dans **Téléchargements / Dashcam Connector**. **Ouvrir** le confie à un lecteur Android compatible avec son format. Les transferts interrompus sont nettoyés avant publication.

## Direct

**Vue en direct** ouvre le lecteur RTSP intégré avec lecture, pause et reprise. Sur V2 Pro, le lecteur utilise l’adresse annoncée par la caméra. Sur V2 Mini, il utilise le canal choisi dans le filtre et le mode de lecture indiqué par le micrologiciel. La version actuelle résout le mode où les canaux disposent d’URL distinctes. La lecture dépend également des codecs et du transport proposés par la caméra.

## Réglages et langues

- **Modèle** sélectionne le protocole V2 Pro ou V2 Mini.
- **Adresse** accepte un nom d’hôte, une adresse IP ou `hôte:port`. Laissez le champ vide pour utiliser l’adresse du profil.
- **Délai réseau** règle le temps d’attente d’une opération, de 1 à 60 secondes.
- **Langue** propose le réglage du système, le français (France) et l’anglais (États-Unis). L’anglais sert de repli quand aucune des langues du téléphone n’est prise en charge.

Les traductions sont livrées en `app/src/main/assets/locales/fr-FR.json` et `en-US.json`. Les libellés des dialogues système suivent les réglages d’Android.

Le périmètre actuel couvre les opérations de lecture et d’export. La configuration du micrologiciel, la modification des réglages de la caméra et la gestion du stockage nécessitent un contrat supplémentaire par modèle.

[Accueil](Home.md) · [Connexion Wi-Fi](Connexion-Wi-Fi.md)
