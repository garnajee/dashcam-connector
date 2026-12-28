# Dashcam Connector

Dashcam Connector is an open-source Android app for **Baseus VD1 Pro 4K**, **V2 Pro**, and **V2 Mini** dashcams. It connects directly to the camera’s Wi-Fi access point for recordings, playback, downloads, and supported settings. The app uses no Baseus account, telemetry, or Internet service. The code is released under the MIT license. [Download the signed APK](https://github.com/garnajee/dashcam-connector/releases/latest)

## Getting started

1. Turn on the camera’s Wi-Fi. In the app, open **Wi-Fi** and choose **Choose the camera network in Android**. On Android 13 or later, you can also enter the exact SSID in the app.
2. Join the camera’s network and select its model in **Settings**. The app requires no location permission. Entering the SSID in the app uses Android’s **Nearby devices** permission.
3. Open **Live view** or **Load recordings**. Tap a video to watch it from the camera or download it to **Downloads / Dashcam Connector**.

All three profiles support a filterable catalogue, progressive playback, downloads with conditional resume, photo capture, and Wi-Fi password changes.

| Model | Automatic address | Model-specific features |
| --- | --- | --- |
| **VD1 Pro 4K** | Wi-Fi gateway, with `192.168.1.254` as a fallback | Front and rear channels, `Baseus/EMR` events, live RTSP, and settings reported by the camera |
| **V2 Pro** | `192.168.1.254` | Channels and settings reported by the camera, plus live RTSP |
| **V2 Mini** | `192.168.1.1` | Paginated catalogue and per-channel live view where supported by the firmware |

For a VD1 Pro 4K, join its `VD1 Pro 4K-…` Wi-Fi network and select the **Baseus VD1 Pro 4K** profile. Entering the SSID in the app can select this profile automatically. [VD1 Pro 4K setup guide](wiki/VD1-Pro-4K.md)

The player opens the video while it loads. Seeking and download resume depend on the firmware’s HTTP responses. The Wi-Fi link and file format affect throughput and startup time.

In **Settings**, you can choose a model, enter a custom address and port, or set the network timeout. The app follows the system language by default. You can also choose French (France) or English (US) manually. English is the fallback for unsupported system languages. The app bundles both translations as JSON. [Camera Wi-Fi and password changes](wiki/Camera-Wi-Fi.md) · [Features and settings](wiki/Features.md)

## Keep incident videos

In the camera catalogue, tap **Select videos** or long-press a video, select one or more videos, and choose **Save to Incidents**. The app saves completed copies in its private storage on the phone, where the camera’s recording loop cannot overwrite them. Open **Incidents** to play or remove the saved copies offline. Saving a copy leaves the original on the camera intact. A firmware command to lock an existing clip has yet to be verified. [Incident copies and event recordings](wiki/Features.md#incidents-and-event-recordings)

## Build and tests

The app runs on Android 10 or later. It is built with native Android APIs and AndroidX Media3, and its Java source and bytecode targets are Java 17. Gradle runs on JDK 25 in CI. Use JDK 25, Android SDK 36, and Android Build Tools 36.0.0 to match that environment.

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

The development APK is in `app/build/outputs/apk/debug/`. GitHub Actions builds an APK when the code, resources, Android tests, or configured build files change. The workflow builds a signed release on the main branch when the signing secrets are available. [Build, signing, and CI](wiki/Build-and-Signing.md)

The camera protocols were traced by static analysis and tested against simulated responses. Wi-Fi connection, playback, and camera settings still need verification on physical cameras. [Wiki](wiki/Home.md) · [Troubleshooting](wiki/Troubleshooting.md)

## Python CLI

The command-line connector is available for Python 3.10 or later on a computer connected to the camera’s Wi-Fi.

```bash
python3 -m dashcam_connector --profile v2-pro list
python3 -m dashcam_connector --profile v2-mini stream --channel rear
python3 -m dashcam_connector --profile v2-mini download 'SD/Event/example.MP4' ./recording.mp4
```

Replace the sample path with a path returned by `list`.
