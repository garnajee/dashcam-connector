# Dashcam Connector

Application Android libre pour accéder aux dashcams **Baseus V2 Pro** et **V2 Mini** depuis le point d’accès Wi-Fi de la caméra. Licence MIT. [Télécharger l’APK signé](https://github.com/garnajee/dashcam-connector/releases/latest)

## Utilisation

1. Activez le Wi-Fi de la caméra, ouvrez **Wi-Fi** dans l’application et choisissez **Rechercher le réseau de la caméra**.
2. Sélectionnez son réseau, saisissez son mot de passe si nécessaire et confirmez la connexion dans Android.
3. Ouvrez **Vue en direct** ou **Charger les fichiers**. Touchez un enregistrement pour le télécharger dans **Téléchargements / Dashcam Connector**.

L’application met les réseaux dont le nom contient Baseus ou Dashcam en tête de liste. Vous pouvez aussi saisir le SSID à la main ou rejoindre le réseau depuis les réglages Android. [Guide Wi-Fi](wiki/Connexion-Wi-Fi.md)

| Fonction | V2 Pro | V2 Mini |
| --- | --- | --- |
| Adresse par défaut | `192.168.1.254` | `192.168.1.1` |
| Catalogue | Catalogue de la caméra | Pages avec filtres par canal et catégorie |
| Export local | Téléchargement avec progression et annulation | Téléchargement avec progression et annulation |
| Direct RTSP | URL annoncée par la caméra | Selon le mode du micrologiciel, flux par canal avant ou arrière |

**Réglages** permet de choisir le modèle, de saisir une adresse et un port personnalisés et de régler le délai réseau. La langue du système est utilisée par défaut. Les locales `fr-FR` et `en-US` sont disponibles dans l’application et stockées en JSON. [Fonctions et réglages](wiki/Fonctionnalites.md)

## Build et tests

Android 10 ou plus récent pour installer l’application. Pour compiler, utilisez le JDK 25, le SDK Android 36 et les Build Tools 36.0.0.

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

L’APK de développement est dans `app/build/outputs/apk/debug/`. GitHub Actions construit un APK lorsque le code, les ressources, les tests Android ou les fichiers de build changent. La branche principale produit une release si les secrets de signature sont configurés. [Build, signature et CI](wiki/Build-et-signature.md)

Les échanges des deux profils ont été établis à partir d’une analyse statique et de réponses simulées. La connexion et le direct sur caméra physique restent à valider. [Wiki](wiki/Home.md) · [Diagnostic](wiki/Diagnostic.md)

## CLI Python

Le connecteur en ligne de commande reste disponible avec Python 3.10 ou plus récent sur un ordinateur connecté au Wi-Fi de la caméra.

```bash
python3 -m dashcam_connector --profile v2-pro list
python3 -m dashcam_connector --profile v2-mini stream --channel rear
python3 -m dashcam_connector --profile v2-mini download 'SD/Event/exemple.MP4' ./enregistrement.mp4
```

Remplacez le chemin de l’exemple par celui renvoyé par `list`.
