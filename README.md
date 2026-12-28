# Dashcam Connector

Application Android libre pour accéder aux dashcams **Baseus VD1 Pro 4K**, **V2 Pro** et **V2 Mini** depuis le point d’accès Wi-Fi de la caméra. Le catalogue, le lecteur, les téléchargements et les réglages pris en charge fonctionnent en local, sans compte Baseus. Licence MIT. [Télécharger l’APK signé](https://github.com/garnajee/dashcam-connector/releases/latest)

## Utilisation

1. Activez le Wi-Fi de la caméra. Dans l’application, ouvrez **Wi-Fi** puis **Choisir le réseau de la caméra dans Android**. Sur Android 13 ou plus récent, vous pouvez aussi saisir le SSID exact dans l’app.
2. Rejoignez le réseau de la caméra et sélectionnez le modèle dans **Réglages**. L’app ne demande pas la localisation. La saisie du SSID dans l’app utilise l’autorisation Android **Appareils à proximité**.
3. Ouvrez **Vue en direct** ou **Charger les fichiers**. Touchez une vidéo pour la visionner depuis la caméra ou la télécharger dans **Téléchargements / Dashcam Connector**.

Les trois profils proposent le catalogue filtrable, la lecture progressive, le téléchargement avec reprise conditionnelle, la capture photo et le changement de mot de passe Wi-Fi.

| Modèle | Adresse automatique | Particularités |
| --- | --- | --- |
| **VD1 Pro 4K** | Passerelle Wi-Fi, repli sur `192.168.1.254` | Avant/arrière, événements `Baseus/EMR`, direct RTSP et réglages annoncés par la caméra |
| **V2 Pro** | `192.168.1.254` | Canaux annoncés par la caméra, direct RTSP et réglages annoncés |
| **V2 Mini** | `192.168.1.1` | Catalogue paginé, direct par canal selon le micrologiciel |

Pour une VD1 Pro 4K, choisissez son réseau Wi-Fi `VD1 Pro 4K-…`, puis le profil **Baseus VD1 Pro 4K**. La saisie du SSID dans l’app peut sélectionner ce profil automatiquement. [Guide VD1 Pro 4K](wiki/VD1-Pro-4K.md)

Le lecteur ouvre la vidéo sans attendre un téléchargement complet. Les déplacements dans la vidéo et la reprise d’un téléchargement dépendent des réponses HTTP du micrologiciel. Le débit et le délai d’affichage dépendent du Wi-Fi et du format des fichiers.

**Réglages** permet de choisir le modèle, de saisir une adresse et un port personnalisés et de régler le délai réseau. La langue du système est utilisée par défaut. Les locales `fr-FR` et `en-US` sont disponibles dans l’application et stockées en JSON. [Guide Wi-Fi et changement de mot de passe](wiki/Connexion-Wi-Fi.md) · [Fonctions et réglages](wiki/Fonctionnalites.md)

## Build et tests

Android 10 ou plus récent pour installer l’application. Pour compiler, utilisez le JDK 25, le SDK Android 36 et les Build Tools 36.0.0.

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

L’APK de développement est dans `app/build/outputs/apk/debug/`. GitHub Actions construit un APK lorsque le code, les ressources, les tests Android ou les fichiers de build changent. La branche principale produit une release si les secrets de signature sont configurés. [Build, signature et CI](wiki/Build-et-signature.md)

Les échanges ont été établis à partir d’une analyse statique et de réponses simulées. La connexion, la lecture et les commandes de réglage restent à valider sur caméra physique. [Wiki](wiki/Home.md) · [Diagnostic](wiki/Diagnostic.md)

## CLI Python

Le connecteur en ligne de commande reste disponible avec Python 3.10 ou plus récent sur un ordinateur connecté au Wi-Fi de la caméra.

```bash
python3 -m dashcam_connector --profile v2-pro list
python3 -m dashcam_connector --profile v2-mini stream --channel rear
python3 -m dashcam_connector --profile v2-mini download 'SD/Event/exemple.MP4' ./enregistrement.mp4
```

Remplacez le chemin de l’exemple par celui renvoyé par `list`.
