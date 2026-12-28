# Baseus VD1 Pro 4K

Le profil **Baseus VD1 Pro 4K** correspond à la PrimeTrip VD1 Pro, référence C01198. La caméra diffuse un point d’accès Wi-Fi 5 GHz. [Guide constructeur](https://security.baseus.com/en-eu/blogs/content/baseus-primetrip-vd1-pro-guide-to-connectivity) · [Manuel C01198](https://fccid.io/2A482C01198/User-Manual/User-manual-3-8586819)

1. Alimentez la caméra et activez son point d’accès.
2. Dans **Wi-Fi**, choisissez son réseau `VD1 Pro 4K-…` dans Android. Sur Android 13 ou plus récent, vous pouvez également saisir le SSID exact dans l’application.
3. Sélectionnez **Baseus VD1 Pro 4K** dans **Réglages → Réglages de l’application**. L’adresse automatique suit la passerelle du Wi-Fi de la caméra. Une adresse personnalisée reste possible.
4. Utilisez **Charger les fichiers** pour ouvrir, visionner ou télécharger un clip. Utilisez **Vue en direct** pour le flux en cours et **Photo** pour une capture sur la caméra.

Le profil sépare les canaux avant et arrière. En choisissant le filtre **Événement**, le catalogue affiche les fichiers du dossier `Baseus/EMR`. Le manuel de la VD1 Pro décrit un déclenchement d’urgence par la commande vocale de verrouillage. Le verrouillage depuis l’app d’une vidéo ancienne n’a pas été établi. [Manuel de la VD1 Pro, commandes et vidéos d’urgence](https://device.report/manual/19254993)

Les réglages de résolution, durée des clips et microphone sont affichés lorsqu’ils sont annoncés. Le changement de mot de passe s’effectue dans **Réglages → Changer le mot de passe Wi-Fi**. Après confirmation, reconnectez le téléphone si la caméra redémarre le réseau. [Guide Wi-Fi](Connexion-Wi-Fi.md)

L’implémentation repose sur les échanges HTTP et RTSP observés dans le SDK CarRecord de l’application Baseus 2.19.0. Les tests simulent ses réponses. La vitesse des transferts, la vidéo en direct et le changement de mot de passe restent à valider sur une VD1 Pro physique.

[Accueil](Home.md) · [Dépannage](Diagnostic.md)
