# Troubleshooting

| Symptom | What to check |
| --- | --- |
| The camera is missing from Android’s Wi-Fi list | Enable the camera’s access point and the phone’s Wi-Fi. On Android 13 or later, enter the exact SSID in the app if you know it. |
| Android refuses to connect | Check the network name, password, and Android confirmation prompt. If Android rejects the connection initiated by the app, join the camera network from Android Wi-Fi settings. |
| Wi-Fi is connected but the catalogue fails to load | Check that the selected network belongs to the dashcam and verify the model and address in **Settings**. On a VD1 Pro 4K, try **Settings → SD card playback mode**. Confirm only when the camera can pause recording. |
| The V2 Mini catalogue is empty | Change the channel or recording type. The initial view shows normal recordings from the front channel. |
| A transfer did not resume | Resume requires a strong ETag and a verifiable HTTP byte range. Restart the download from the catalogue once the network is available. |
| The live stream will not play | Check the Wi-Fi connection and camera mode, then tap **Retry**. The built-in RTSP player uses TCP and codecs supported by Media3. |
| Seeking does not work during clip playback | The file and the camera’s HTTP server must support access to the relevant range of the video. Open a downloaded copy if needed. |
| A recording is missing from Incidents in v0.4.0 | Check that **Save to Incidents** finished copying it. Reconnect to the camera and check available storage before trying again. Saved copies can be played from **Incidents** offline. |
| Changing the password disconnected Wi-Fi | Wait for the camera network to reappear in Android. Forget the old network connection and enter the new password. |

## Report an issue

Open **Settings → Diagnostics** and tap **Clear**, then reproduce the failure. Return to **Diagnostics** and tap **Export .txt** to save the complete report as an attachment. Use **Copy** or **Share** if you prefer text. Include the camera firmware version if you know it and describe the action that failed.

The local history shows Wi-Fi state, the command number, HTTP and camera status codes, transfer results, and player events. It excludes credentials, SSIDs, URLs, filenames, and recording content. The app keeps the history in private storage and shares it only when you choose.

[Home](Home.md) · [Issues](https://github.com/garnajee/dashcam-connector/issues)
