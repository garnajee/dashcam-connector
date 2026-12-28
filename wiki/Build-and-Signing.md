# Build, signing, and CI

## Build locally

Use JDK 25, Android SDK 36, and Android Build Tools 36.0.0 to match CI. The wrapper pins Gradle 9.8.2 and verifies the SHA-256 of its distribution. The native Android app uses AndroidX Media3 and compiles with Java 17 source and target compatibility.

```bash
export ANDROID_HOME=/path/to/android-sdk
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleDebug
```

The Android build system automatically signs the `debug` variant with the machine’s development key.

## Sign a local release

Use your own PKCS#12 keystore. Pass the file path, keystore password, key alias, and key password through the Gradle process environment.

| Variable | Value |
| --- | --- |
| `DASHCAM_KEYSTORE_PATH` | Path to the keystore |
| `DASHCAM_KEYSTORE_PASSWORD` | Keystore password |
| `DASHCAM_KEY_ALIAS` | Key alias |
| `DASHCAM_KEY_PASSWORD` | Key password |

```bash
./gradlew :app:assembleRelease
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose --print-certs \
  app/build/outputs/apk/release/app-release.apk
```

Use the same signing certificate for Android updates to the same app. Keep a private backup of the key. The release variant enables code and resource shrinking.

The release APK comes with a `.sha256` file. The certificate SHA-256 reported by `apksigner verify --print-certs` for versions 0.1.0, 0.2.0, and 0.3.0 is `f2ca625731c31a738692def2a174340e16c35183c4ffcff8c3b59f6f0a7d904f`. [Releases](https://github.com/garnajee/dashcam-connector/releases)

## GitHub Actions

The **Android APK** workflow runs when Android source, resources, tests, or build files listed in its path filters change. It also supports manual runs. Changes to the wiki, README, journal, or Python CLI are outside those path filters.

The job runs Android JVM tests and lint, assembles an APK, and verifies its signature. On `main`, it signs a release with the repository’s persistent key when the following secrets are available. Pull requests and other branches produce a development APK.

- `DASHCAM_KEYSTORE_BASE64` contains the Base64-encoded PKCS#12 keystore.
- `DASHCAM_KEYSTORE_PASSWORD`, `DASHCAM_KEY_ALIAS`, and `DASHCAM_KEY_PASSWORD` match the keystore values.

The decoded keystore is temporary. Each successful run makes its APK available as a workflow artifact. [Android APK workflow](https://github.com/garnajee/dashcam-connector/actions/workflows/android.yml)

[Home](Home.md)
