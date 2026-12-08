# Phone Screen Webcam — Android sender

Streams this phone's **display** (MediaProjection) to the Windows receiver over
USB or Wi-Fi. The Windows side exposes it as a normal camera
(**Phone Screen Webcam**). This app captures the screen only — there is no
camera or microphone feed.

## Build

- Android Studio with JDK 17, or
- `gradle assembleDebug` (Gradle 8.7, AGP 8.5).

GitHub Actions (`.github/workflows/build-android.yml`) produces a debug APK
artifact. Install it with `adb install app-debug.apk` or by opening the file on
the phone.

## Run — USB (recommended)

USB uses the Android Debug Bridge instead of Wi-Fi:

1. On the phone enable **Developer options → USB debugging**.
2. Connect USB, tap **Allow** on the debugging prompt.
3. In the Windows app click **Set up USB (ADB reverse)**.
4. Here choose **USB**, then **Start screen sharing** and approve capture.

The app connects to `127.0.0.1:8080`; adb forwards that to the PC. No Wi-Fi,
no IP address, no firewall rule. If the cable is reconnected, press
**Set up USB** in the Windows app again.

## Run — Wi-Fi / LAN

1. Start the Windows receiver and note its IPv4 address.
2. Choose **Wi-Fi / LAN** here.
3. Press **Find PC** (UDP broadcast on port 8099) or type the address.
4. **Start screen sharing**, then approve Android's capture prompt.

Both devices must be on the same network; allow TCP 8080 and UDP 8099 through
the Windows firewall.

## Settings

| Setting | Options | Notes |
| --- | --- | --- |
| Resolution | 720p / 1080p | Longest edge of the captured screen; the PC scales to 1280×720. |
| Frame rate | 15 / 30 fps | Lower is more stable on slow links. |
| JPEG quality | 60 / 75 / 88 | Higher is sharper but uses more bandwidth. |

Settings are remembered between runs.

## Behaviour

- Runs as a foreground service with a persistent notification and a **Stop**
  action, so capture continues while you use other apps.
- Automatically reconnects to the PC every second if the connection drops.
- Handles rotation and display-size changes by resizing the virtual display.
- Stops cleanly when capture permission is revoked (Android 14+ callback).

## Limitations

- Captures the screen only; protected/DRM windows may appear black.
- Android requires a capture-permission prompt for each session and shows a
  privacy indicator while mirroring.
- USB mode requires an authorized ADB connection; some locked-down phones
  disable USB debugging.
- The stream is unauthenticated and unencrypted. Use a trusted network or USB.
