# Connexion au Wi-Fi de la caméra

1. Allumez la caméra et activez son point d’accès Wi-Fi depuis ses commandes.
2. Ouvrez **Wi-Fi** dans Dashcam Connector puis **Choisir le réseau de la caméra dans Android**.
3. Sélectionnez le réseau de la dashcam. Saisissez son mot de passe si nécessaire et revenez dans l’application.
4. Vérifiez le modèle dans **Réglages → Réglages de l’application**. Lancez le catalogue ou le direct.

Android gère la recherche et la sélection du réseau dans son propre panneau Wi-Fi. Ce parcours fonctionne sur Android 10 et les versions suivantes. Dashcam Connector n’accède pas à la localisation. À partir d’Android 13, **Se connecter par nom de réseau** permet aussi de fournir le SSID exact dans l’application. Ce parcours utilise **Appareils à proximité**, puis la confirmation Android. L’app propose automatiquement un profil si le SSID saisi indique VD1 Pro 4K, V2 Mini ou V2 Pro et que son adresse est automatique.

**Libérer la connexion à la caméra** termine une connexion demandée par l’application. Une connexion faite dans les réglages Android se gère depuis ces mêmes réglages. Le catalogue, le téléchargement et le lecteur utilisent le Wi-Fi sélectionné. Une caméra peut fournir cette liaison sans donner accès à Internet.

## Changer le mot de passe

Une fois connecté à votre caméra, ouvrez **Réglages → Changer le mot de passe Wi-Fi**. Saisissez deux fois huit caractères ASCII alphanumériques, dont au moins une lettre et un chiffre, puis confirmez. Les trois profils utilisent la commande locale du modèle. La VD1 Pro gère elle-même le redémarrage du point d’accès selon le micrologiciel. L’app ne conserve pas le nouveau mot de passe dans ses réglages.

Attendez que le réseau réapparaisse. Rejoignez-le avec le nouveau mot de passe. Si Android essaie encore l’ancien, utilisez **Oublier** pour ce réseau dans les réglages Wi-Fi puis rejoignez-le à nouveau. Si la caméra coupe la liaison avant l’accusé de réception, l’app indique que le résultat reste à vérifier. Faites cette vérification avant de répéter le changement.

[Accueil](Home.md) · [Diagnostic](Diagnostic.md)
