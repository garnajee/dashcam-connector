# Baseus VD1 Pro 4K

The **Baseus VD1 Pro 4K** profile is for the PrimeTrip VD1 Pro, model C01198. The camera broadcasts a 5 GHz Wi-Fi access point. [Baseus connection guide](https://security.baseus.com/en-eu/blogs/content/baseus-primetrip-vd1-pro-guide-to-connectivity) · [C01198 manual](https://fccid.io/2A482C01198/User-Manual/User-manual-3-8586819)

1. Power on the camera and enable its access point.
2. In **Wi-Fi**, select its `VD1 Pro 4K-…` network in Android. On Android 13 or later, you can also enter the exact SSID in the app.
3. Select **Baseus VD1 Pro 4K** under **Settings → App settings**. The app verifies the camera’s identification response on Wi-Fi and starts the camera’s local heartbeat before using its controls. It can use the Wi-Fi gateway, DHCP server or fixed local address, or an address you provide.
4. Use **Load recordings** to find, watch, or download a clip. Use **Live view** to open the current stream or **Photo** to take a snapshot on the camera.

The profile separates the front and rear channels. When you select the **Event** filter, the catalogue shows files in `Baseus/EMR`. The VD1 Pro manual describes a voice command that triggers emergency recording. A Wi-Fi command to lock a clip that was already recorded has yet to be verified. You can download a copy to the phone, or save it privately in **Incidents**. [VD1 Pro manual, controls and emergency recordings](https://device.report/manual/19254993) · [Incidents](Features.md#incidents-and-event-recordings)

If the catalogue is unavailable in video mode, open **Settings → SD card playback mode**. The app asks before switching because playback mode can pause recording. It requests video mode again when the operation ends or you close the player if the camera may have switched to playback mode. If the camera does not acknowledge the switch back, check whether it is recording. Use **Settings → Diagnostics** to export a report. [Troubleshooting](Troubleshooting.md#report-an-issue)

The app shows video resolution, clip length, and microphone settings when the camera reports them. Change the password in **Settings → Change Wi-Fi password**. After confirming, reconnect the phone if the camera restarts its network. [Camera Wi-Fi guide](Camera-Wi-Fi.md)

The implementation follows the HTTP and RTSP traffic paths observed in the CarRecord SDK of the Baseus 2.19.0 app. Tests simulate the SDK’s responses. Transfer speed, live playback, and password changes still need verification on a physical VD1 Pro.

[Home](Home.md) · [Troubleshooting](Troubleshooting.md)
