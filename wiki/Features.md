# Features

Dashcam Connector uses the camera’s local Wi-Fi for recording access and camera controls. It uses no Baseus account, telemetry, or Internet service. The Android app uses native UI and AndroidX Media3 for playback.

## Camera catalogue

**Load recordings** reads the camera’s storage. Each row shows the recording name and, when available, its date and size. Filter by camera channel and by **Normal**, **Event**, or **Photo**. The V2 Mini loads pages and initially shows normal recordings from the front channel. The V2 Pro loads the catalogue reported by the camera, with front, rear, and cabin views if supported. The VD1 Pro 4K supports front and rear channels and identifies categories from the catalogue’s folders.

## Watch or download a recording

Tap a video and choose **Watch** to start playback from the camera. You can seek when the file format and HTTP server allow it. To save a copy in shared storage, choose **Download**. A completed file appears in **Downloads / Dashcam Connector**. **Open** hands it to a compatible Android player.

The app downloads files progressively, and you can cancel the transfer. After an interruption, a download can resume using an HTTP byte range if the camera provides a strong validator that proves the bytes still belong to the same recording. The app removes incomplete output after a permanent failure. Actual transfer speed depends on the Wi-Fi link and firmware.

## Live view, photos, and camera settings

**Live view** opens the built-in RTSP player with a short startup buffer. On the VD1 Pro and V2 Pro, it checks that the reported stream uses the configured camera host. On the V2 Mini, it uses the channel selected in the catalogue filter and the streaming mode reported by the firmware. V2 Mini live view is available in modes where the channels have separate URLs. Media3 platform diagnostics are disabled.

**Photo** tells the camera to take and save a snapshot. On the VD1 Pro and V2 Pro, **Camera settings** lets you change video resolution, clip length, and microphone settings using values offered by the firmware. All three profiles can change the camera’s Wi-Fi password. [Camera Wi-Fi and password changes](Camera-Wi-Fi.md)

## Incidents and event recordings

In the camera catalogue, tap **Select videos** or long-press a video, select one or more videos, then choose **Save to Incidents**. The app copies the selected videos to its private storage on the phone and shows a copy only after it finishes. If you cancel a batch, earlier completed copies stay in **Incidents**. Open **Incidents** to play or remove those copies offline. Saving a copy leaves the camera’s original file intact. Android removes private copies if you uninstall the app or clear its data.

The **Event** filter shows files that the camera itself classifies as events. The V2 Mini manual documents a physical button for locking the clip currently being recorded. A firmware command to lock an existing clip or move it into a protected folder has yet to be verified. [V2 Mini manual, physical controls](https://device.report/m/ddbd996176d37bddfe6d5027fc1a522f1aadca2209fc67e7f2c02a4737fb8758.pdf#page=5)

## App settings and languages

- **Camera model** selects the VD1 Pro 4K, V2 Pro, or V2 Mini profile.
- The address accepts a host name, IP address, or `host:port`. Leave it blank to use the profile’s default address.
- The network timeout sets how long an operation can wait, from 1 to 60 seconds.
- **App language** defaults to **System language**. French (France) and English (US) are available for manual selection. English is the fallback when the phone’s language is unsupported.

Translations are stored in `app/src/main/assets/locales/fr-FR.json` and `en-US.json`. Android controls the language of system dialogs. Other camera functions depend on the confirmed commands for each model and firmware.

[Home](Home.md) · [Camera Wi-Fi](Camera-Wi-Fi.md)
