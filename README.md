# Android Phone Screen Webcam

Captures the **phone display** with Android MediaProjection and streams JPEG frames over TCP to the Windows receiver.

## Build
Use Android Studio with JDK 17, or run `gradle assembleDebug` with Gradle 8.7. GitHub Actions builds a release APK artifact.

## Run
1. Start the Windows receiver.
2. Find the PC's local IPv4 address (`ipconfig` on Windows).
3. Enter the address and port 8080 here.
4. Tap Start screen sharing and approve Android's capture prompt.

Both devices must be on the same Wi-Fi. Allow the receiver through Windows Firewall.

## Current MVP limits
Wi-Fi only. USB/ADB, QR pairing, authentication, encryption, audio, automatic discovery and adaptive quality are not included. Android protected/DRM windows may appear black. A screen-capture permission prompt is required for each session.
