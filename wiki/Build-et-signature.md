# Build, signature et CI

## Compiler sur un poste

Prérequis de build utilisés pour la version 0.1.0. JDK 25, Android SDK 36 et Build Tools 36.0.0. Le wrapper épingle Gradle 9.8.2 et contrôle le SHA-256 de sa distribution. Le code Java est compilé avec le niveau de langage 17.

```bash
export ANDROID_HOME=/chemin/vers/android-sdk
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleDebug
```

Le système de build Android signe automatiquement la variante `debug` avec la clé de développement de la machine.

## Signer une release locale

Utilisez votre propre conteneur de signature PKCS#12. Fournissez le chemin du fichier, son mot de passe, l’alias et le mot de passe de la clé via l’environnement du processus Gradle.

| Variable | Contenu |
| --- | --- |
| `DASHCAM_KEYSTORE_PATH` | Chemin du conteneur de signature |
| `DASHCAM_KEYSTORE_PASSWORD` | Mot de passe du conteneur |
| `DASHCAM_KEY_ALIAS` | Alias de la clé |
| `DASHCAM_KEY_PASSWORD` | Mot de passe de la clé |

```bash
./gradlew :app:assembleRelease
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose --print-certs \
  app/build/outputs/apk/release/app-release.apk
```

Utilisez le même certificat pour livrer des mises à jour Android de la même application. Gardez une sauvegarde privée de la clé. Le choix de la variante release active la réduction du bytecode et des ressources.

L’APK de la version 0.1.0 est accompagné d’un fichier `.sha256`. Après `apksigner verify --print-certs`, le SHA-256 du certificat de cette release est `f2ca625731c31a738692def2a174340e16c35183c4ffcff8c3b59f6f0a7d904f`. [Release 0.1.0](https://github.com/garnajee/dashcam-connector/releases/tag/v0.1.0)

## GitHub Actions

Le workflow **Android APK** se déclenche sur les modifications des sources, ressources, tests Android et fichiers de build qu’il liste explicitement. Les changements apportés à ce wiki, au README, au journal et à la CLI Python sont hors de ce périmètre. Un lancement manuel reste disponible.

Le job exécute les tests JVM Android et lint, assemble un APK et contrôle sa signature. Sur `main`, il assemble la release avec la clé persistante du dépôt si les secrets suivants sont présents. Les demandes de fusion et autres branches produisent un APK de développement.

- `DASHCAM_KEYSTORE_BASE64` contient le PKCS#12 encodé en Base64.
- `DASHCAM_KEYSTORE_PASSWORD`, `DASHCAM_KEY_ALIAS` et `DASHCAM_KEY_PASSWORD` correspondent aux valeurs du conteneur.

Le fichier de clé décodé est temporaire. Chaque exécution réussie fournit son APK dans les artefacts de l’onglet Actions. [Workflow Android APK](https://github.com/garnajee/dashcam-connector/actions/workflows/android.yml)

[Accueil](Home.md)
