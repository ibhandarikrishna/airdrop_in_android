# Air Share – setup and test guide (2026-12-09)

Offline file sharing from Android to iPhone, iPad and Mac. Nothing is installed on the Apple device; it uses Safari.

## Build (one time)
1. Install Android Studio (it includes the Android SDK and Gradle). This is the only step that needs internet.
2. Open this folder in Android Studio and let it sync. It reads `gradle/wrapper/gradle-wrapper.properties`.
   To build from the command line too, run *Tools › Gradle › Generate wrapper* (or `gradle wrapper`) once.
3. Connect your Android phone (Android 10 or newer) with USB debugging on, then press **Run**.

## Use (no internet needed)
**Phone hotspot mode** works anywhere: no router, no mobile data.
1. Open Air Share and tap **Phone hotspot**. Allow the "Nearby devices" (or Location) permission.
2. iPhone: open the Camera, scan QR **1** and tap **Join**. iOS may say "No Internet Connection"; that's expected.
3. Tap **2. Open page** on Android. Scan QR **2** with the iPhone Camera and Safari opens.
4. MacBook: open Wi-Fi from the menu bar, select the hotspot network shown in the app, and enter its password. Stay connected if macOS reports no internet. Tap **2. Open page** on Android, then type the displayed base address in Safari and enter the 8-character code on the page; uppercase or lowercase is fine. Or use **Share link** to send the full link. This works only on the local network and doesn’t use a public URL shortener.
5. iPhone → Android: tap **Choose photos or files**. When using the transfer page in an Android browser, its photos/videos button opens the regular file browser to select the original file.
   Android → iPhone: add files in the app (or use *Share → Air Share* from the Gallery), then tap **Save** in Safari.

**Same Wi-Fi mode:** both devices are on the same router; only QR 2 is used. On MacBook, open the displayed address in Safari or use **Share link**. Traffic stays on the local network.
It doesn't work on networks with "client isolation" (many hotel and office networks).

## Android app-to-app
1. On both Android phones, open Air Share and start sharing. Put them on the same Wi-Fi, or start **Phone hotspot** on one phone and connect the other phone to it; the connected phone can start with **Same Wi-Fi**.
2. On the sending phone, add files or choose **Add a folder**, then tap **Find nearby Air Share apps** and **Send** next to the receiving phone.
3. On the receiving phone, approve the incoming transfer. Files are saved under the usual `LocalShare` media folders; files selected from a folder keep their folder path.

Both apps must remain open and on the same local network. No browser is involved. Discovery may be blocked by Wi-Fi client isolation.

## Where files go
- On Android: `Pictures/LocalShare`, `Movies/LocalShare`, `Download/LocalShare` (app-to-app folder transfers retain subfolders below these locations)
- On iPhone: **Files › Downloads**. For the Photos app: tap **View**, press and hold the image, then **Save to Photos**.

## Troubleshooting
| Problem | Fix |
|---|---|
| "Turn off your normal mobile hotspot" | Turn off the regular tethering hotspot, and try turning Wi-Fi off. |
| "Location is turned off" (Android 10–12) | Turn on Location. The local-only hotspot API requires it. |
| Safari can't load the page | Check the iPhone is still connected to the phone's hotspot Wi-Fi. Keep the Android app open (the screen stays on). |
| An Android phone can't open the page while mobile data is on | Android may route the browser over mobile data because the Air Share hotspot has no internet. Temporarily turn off mobile data or disable automatic switching to mobile data, then retry. Or connect both phones to the same Wi-Fi and choose **Same Wi-Fi**. |
| "This link has expired" | Every start makes a new secret key. Scan the QR code again. |

## Known limits (v0.1)
- The transfer stops if the Android app is closed. A foreground service could fix this.
- Plain HTTP (no HTTPS) on a private, password-protected network, plus a random per-session key.
  Safari's "Share sheet" (Web Share API) needs HTTPS, so saving to Photos is a long-press.
- This is not real AirDrop. A normal Android app can't use AirDrop's Wi-Fi link (AWDL).
