# Air Share

Offline file sharing from Android to iPhone, iPad, Mac and other Android phones, a bit like AirDrop. Apple devices use their browser (Safari), so nothing needs to be installed on them. Files are sent as originals: no compression, and they keep their original names.

- **App:** Air Share (`com.localshare.app`), version 0.1.0
- **Runs on:** Android 10 (API 29) or newer
- **Works with:** any device with a browser (iPhone, iPad, Mac, Windows, Linux) and other Android phones running Air Share
- **Internet:** not needed. Everything stays on the local Wi-Fi or on the phone's own hotspot.

For step-by-step use and troubleshooting, see [setup-guide-2026-12-09.md](setup-guide-2026-12-09.md).

## Contents
- [Features](#features)
- [How it works](#how-it-works)
- [Using the app](#using-the-app)
- [Building](#building)
- [Folder structure](#folder-structure)
- [Architecture](#architecture)
- [Design](#design)
- [HTTP API](#http-api)
- [Where files are saved](#where-files-are-saved)
- [Permissions](#permissions)
- [How Air Share stays safe](#how-air-share-stays-safe)
- [Known limits](#known-limits)

## Features
- **Android → iPhone, iPad or Mac:** pick files in the app, or share them from Gallery or Files with *Share → Air Share*. The other device scans a QR code and downloads them in Safari.
- **iPhone, iPad or Mac → Android:** upload photos, videos or any file from the browser page. They're saved on the phone.
- **Android → Android:** the receiving phone scans the sender's QR code, then files sync automatically both ways, just like the browser page.
- **Download all:** one button on the browser page saves every shared file as a single ZIP. It skips files that device already downloaded, and anything that failed is included the next time you tap it.
- **Original quality:** photos, videos and music are sent byte-for-byte, with no re-encoding. The app uses the document picker rather than the photo picker, so it gets the original file.
- **Original file names and extensions:** names are read from Android's `DISPLAY_NAME`. When a name has no extension, one is added based on the file type.
- **Whole folders:** add a folder, and its subfolders are kept on the receiving side.
- **Two connection modes:**
  - **Phone hotspot:** the phone creates its own private Wi-Fi. It works anywhere, with no router.
  - **Same Wi-Fi:** both devices on the same router.
- **QR codes for everything:** one to join the hotspot Wi-Fi, one to open the page. A Mac can also type the address and the 10-character code instead.
- **Security built in:** a per-session code, local network only, guessing lockout, and a confirmation before connecting. See [How Air Share stays safe](#how-air-share-stays-safe).

## How it works

```mermaid
flowchart LR
    subgraph Sender["Android phone (sender)"]
        UI["App screen<br/>(Compose)"] --> VM[ShareViewModel]
        VM --> Store["TransferStore<br/>(shared + received files)"]
        VM --> Server["LocalHttpServer<br/>http://ip:port"]
        Server --> Store
    end
    Browser["iPhone / Mac browser<br/>(index.html)"] -- "scan QR: http://ip:port/#CODE" --> Server
    Receiver["Android phone (receiver)<br/>RemoteClient"] -- "scan QR, confirm, sync every 2s" --> Server
```

1. When you start sharing, the app starts a small HTTP server on the phone (port 8080, or a free port) and creates a new random 10-character code.
2. The QR code holds `http://<phone-ip>:<port>/#<CODE>`. The code is in the `#` part, so the browser never sends it as part of the page address.
3. The web page (`index.html`, bundled in the app) reads the code and calls the API with `?k=CODE`. It lists the shared files, downloads them, and uploads files to the phone.
4. **App to app:** the receiving phone does exactly what the browser does. Every 2 seconds it:
   - downloads new files the sender shares;
   - uploads any files added on the receiving phone.

   Each file transfers once. If the sender stops sharing, the receiver keeps showing "Reconnecting" until you tap **Disconnect**.

## Using the app
| I want to… | Do this |
|---|---|
| Send to iPhone or Mac | Tap **Start phone hotspot** or **Use the same Wi-Fi**, then add files. On the iPhone, scan the QR codes; on the Mac, open the address and type the code. |
| Receive from iPhone or Mac | Start the same way. On the browser page, tap **Choose photos or videos**. |
| Send to another Android | Start sharing and add files. The other phone joins the same Wi-Fi or your hotspot, taps **Scan QR from other phone** (or **Enter address and code**), then **Connect**. |
| Stop | Tap **Stop sharing**, or **Disconnect** on the receiving phone. The next session gets a new code. |

Full walkthrough: [setup-guide-2026-12-09.md](setup-guide-2026-12-09.md).

## Building
**GitHub Actions (CI):** `.github/workflows/build-apk.yml` runs on every push to `main`, or manually.
- It runs JDK 17 and Gradle 8.11.1, then `gradle assembleDebug`.
- The APK is uploaded as a workflow artifact and published to the `latest-debug` pre-release, so you can download it straight to a phone.

**Locally:** open the folder in Android Studio. It brings the Android SDK and Gradle. Sync, then press **Run** with a phone connected over USB debugging. The repo has no `gradle-wrapper.jar`; run `gradle wrapper` once if you want to use `./gradlew`.

| Tool / library | Version |
|---|---|
| Android Gradle Plugin | 8.7.3 |
| Kotlin + Compose compiler plugin | 2.1.0 |
| Gradle | 8.11.1 |
| compileSdk / targetSdk / minSdk | 35 / 35 / 29 |
| Jetpack Compose BOM (Material 3) | 2024.12.01 |
| AndroidX core-ktx · activity-compose · lifecycle | 1.15.0 · 1.9.3 · 2.8.7 |
| ZXing core (QR generation, offline) | 3.5.3 |
| Google Play services code scanner (QR scanning, no camera permission) | 16.1.0 |

The HTTP server is hand-written; no web-server library is used.

## Folder structure
```
airdrop_in_android/
├── README.md                     ← this file
├── setup-guide-2026-12-09.md     ← how to build, use and troubleshoot
├── build.gradle.kts              ← plugin versions (AGP, Kotlin, Compose)
├── settings.gradle.kts           ← project name and repositories
├── gradle.properties             ← Gradle/AndroidX settings
├── gradle/wrapper/               ← Gradle wrapper version (8.11.1)
├── .github/workflows/
│   └── build-apk.yml             ← CI: builds the debug APK and publishes "latest-debug"
├── .claude/skills/apple-design/  ← Apple design-guideline reference for AI coding assistants; not part of the app
└── app/
    ├── build.gradle.kts          ← SDK levels and dependencies
    └── src/main/
        ├── AndroidManifest.xml   ← permissions, launcher, "Share → Air Share" intents
        ├── assets/web/
        │   └── index.html        ← the page browsers open (download / upload / code entry)
        ├── res/                  ← launcher icon, app name, theme
        └── java/com/localshare/app/
            ├── LocalShareApp.kt      ← Application class
            ├── MainActivity.kt       ← entry point; handles files shared from other apps
            ├── ShareViewModel.kt     ← app state: start/stop sharing, session code, QR scan, app-to-app sync loop
            ├── data/
            │   └── TransferStore.kt  ← list of shared files; saves received files to MediaStore (names, folders, free-space checks)
            ├── net/
            │   ├── LocalHttpServer.kt   ← HTTP server: page, file list, downloads, uploads, security checks
            │   ├── HttpStreams.kt       ← byte ranges (video playback) and chunked downloads
            │   ├── RemoteClient.kt      ← app-to-app client (talks to another phone's server like a browser)
            │   ├── HotspotController.kt ← starts/stops Android's local-only hotspot
            │   ├── NetworkUtils.kt      ← finds the phone's Wi-Fi / hotspot IP address
            │   └── PeerDevice.kt        ← address and code of another phone
            └── ui/
                ├── AppScreen.kt      ← the whole Compose UI (share, QR pass, Send/Receive, dialogs)
                ├── IosComponents.kt  ← iOS-style parts: grouped cells, buttons, segmented control, pairing pass
                ├── QrCode.kt         ← makes QR bitmaps (page link and Wi-Fi join codes)
                └── Theme.kt          ← iOS-style palette (light/dark) and type scale
```

## Architecture
- **UI (`ui/AppScreen.kt`):** Jetpack Compose with Material 3, styled like an iOS app (see [Design](#design)). It shows the share options, the QR "pairing pass" with the code, and a Send/Receive segmented control with progress. It also shows the "Receive from another phone" scan section and the confirmation dialogs.
- **State (`ShareViewModel`):** owns the server, the hotspot and the session code, and exposes `StateFlow`s to the UI.
  - `start(mode)` / `stop()`: start and stop sharing.
  - `connectFromQr()`: validates a scanned code. `confirmConnection()` then runs the sync loop.
- **Files (`TransferStore`):**
  - Outgoing files are content URIs, so they're streamed straight from storage and never copied.
  - Incoming files are written to MediaStore as "pending" and only published when complete. Failed transfers are deleted.
- **Network (`net/`):** `LocalHttpServer` handles one request per connection on a thread pool. `RemoteClient` uses `HttpURLConnection` with timeouts and size limits.
- **Web page (`assets/web/index.html`):** a single self-contained file with no external scripts or fonts, so it works with no internet.

## Design
The app and the browser page share one iOS-style look (based on Apple's Human Interface Guidelines), so the experience feels the same on Android, iPhone and Mac.
- **Layout:** a large title, then inset grouped sections (rounded white cells on a light gray background) with small uppercase headers and footnotes. A segmented control switches between Send and Receive. Content is capped at 640 dp wide on tablets.
- **Pairing pass:** the QR code and the 10-character code sit on a white card with a dashed "tear line", like a boarding pass. It stays white in dark mode so the QR always scans.
- **Buttons:** one filled blue button for the main action on each screen, light blue "tinted" buttons for other actions, and red text for actions that stop or remove something.
- **Light and dark mode:** both follow the system setting. The web page also supports high-contrast mode.
- **Readable colors:** every text color meets WCAG AA contrast (at least 4.5:1). Apple's standard blue `#007AFF` is only 4.02:1 on white, so the app uses `#0066CC` (5.57:1) in light mode and `#409CFF` in dark mode.
- **Text size:** uses the iOS type scale (34 large title, 17 body, 13 footnote) in `sp`, so it follows the phone's font size setting.
- **Touch targets:** buttons and rows are at least 44–50 dp tall.
- **Motion:** none in the app. On the web page, the connected dot pulses gently, and this is turned off when the device has "reduce motion" on.

## HTTP API
All routes except `/` need `?k=<CODE>`. The code isn't case-sensitive.

| Method | Path | What it does |
|---|---|---|
| GET | `/` or `/index.html` | The browser page |
| GET | `/api/info` | `{device, files:[{id, name, size, mime, folder}], free}` — files shared from this phone, and how many bytes it can still receive. Downloads requested with `&batch=<id>` can be checked with `&batches=<id>,<id>`. |
| GET | `/dl/{id}` | Download a file (original bytes). `&inline=1` shows images and videos in the browser. Supports `Range` requests when the file size is known, which Safari needs to play video. |
| GET | `/zip?ids=1,2,3` | Several files as one uncompressed ZIP, used by **Download all**. |
| GET | `/thumb/{id}` | Small preview of a shared photo. |
| POST | `/up?name=&folder=` | Upload a file. The raw body needs `Content-Length`. Returns 507 if the phone is out of space. |

## Where files are saved
- **On Android:**
  - photos go to `Pictures/LocalShare`;
  - videos go to `Movies/LocalShare`;
  - everything else goes to `Download/LocalShare`.

  Subfolders are kept for folder transfers.
- **On iPhone:** **Files › Downloads**. **Download all** saves a ZIP there; tap it to unpack it. To put a photo in Photos, tap **View**, long-press the image, then **Save to Photos**.
- **On Mac:** the browser's Downloads folder.

## Permissions
| Permission | Why |
|---|---|
| `INTERNET` | Needed by Android to open any network socket (the local server). No internet traffic is made. |
| `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE` | Find the Wi-Fi IP address and start the local-only hotspot. |
| `ACCESS_FINE_LOCATION` (Android 10–12 only) | Required by Android for the local-only hotspot. Location is not used. |
| `NEARBY_WIFI_DEVICES` (Android 13+, `neverForLocation`) | Same, on newer Android versions. |

There's no storage permission: files are picked with the system picker and saved through MediaStore. There's no camera permission either, because QR scanning uses Google Play services' scanner. Play services downloads that scanner once, so open the app while online the first time. Without it, use **Enter address and code**. `allowBackup` is off.

## How Air Share stays safe

Air Share runs a small web server on the phone while sharing is on. These protections keep it limited to the devices you choose.

### Only devices you invite can connect
- **Secret code per session.** Every time sharing starts, the app creates a new random 10-character code (about 50 bits of randomness). It's part of the QR code, and you can also type it on a Mac. Every request except the start page needs the code, so old QR codes and links stop working after a restart.
- **Codes can't be guessed.** After 10 wrong codes, the sending device is blocked for 5 minutes. Codes are compared in constant time, so response timing doesn't give anything away.
- **Local network only.** The server refuses connections from outside your local network or hotspot, such as mobile data, VPN or the internet. Only private addresses (192.168.x, 10.x, 172.16–31.x, link-local, IPv6 ULA) are allowed.
- **Websites can't hijack the server.** Requests must use the phone's IP address from the QR code. Requests made through a hostname are rejected, which blocks DNS-rebinding attacks.
- **The code is never broadcast.** The old "find nearby phones" discovery was removed because it advertised the code on the network.

### Phone-to-phone connections need your confirmation
- When you scan another phone's QR code, the app checks that it points to a phone on your local network, never an internet address or this phone itself. Then it asks **"Connect to this phone?"** before it exchanges any file.
- The app doesn't follow redirects, and it limits the size of the file list it accepts from the other phone.

### Received files can't harm the phone
- **Safe file names.** Names are cleaned: path parts (`../`), control characters, and invisible direction-changing characters are removed. Those characters could make `photo‮gpj.apk` look like a photo.
- **Saved only to Air Share folders.** Files go only into the `LocalShare` folders in Pictures, Movies and Download, through Android's MediaStore. They can't overwrite other files.
- **Storage can't be filled.** A transfer is refused, or stopped, if it would leave less than 200 MB free. Unfinished files are deleted.
- **Active files are sandboxed.** HTML, SVG, XML or JavaScript files that you share always download instead of opening in the browser, so they can't run scripts with your code.

### The server can't be overloaded
- At most 32 connections at once.
- Request headers must arrive within 15 seconds and be no bigger than 16 KB.
- Error logs don't include file names or codes.

### What it doesn't protect against
- **No encryption (plain HTTP).** Browsers would show certificate warnings for a self-signed HTTPS certificate on a local IP, so Air Share uses plain HTTP. On **Same Wi-Fi**, other people on that network could see what you transfer. On public or café Wi-Fi, use **Phone hotspot** instead. It's a private, password-protected network that only your devices join, and the app shows this warning in Same Wi-Fi mode.
- **Anyone with the code can send you files.** Treat the QR code and the 10-character code like a password: only show them to people you want to share with. Stop sharing when you're done, and the next session gets a new code.

## Known limits
- **Keep the app open.** Transfers stop if the app is closed. A foreground service could fix this later.
- **Plain HTTP**, so Safari's Share sheet (Web Share API, which needs HTTPS) isn't available. Save photos with a long-press instead.
- **Not real AirDrop.** Android apps can't use Apple's AWDL Wi-Fi link, so devices need the same Wi-Fi or the phone's hotspot.
- **Wi-Fi "client isolation"** blocks Same Wi-Fi mode. This is common on hotel, office and public networks; use Phone hotspot instead.
- **Choosing many photos on an iPhone is slow to start.** After you tap Done, Safari prepares the photos one by one (converting them or fetching them from iCloud if needed), and the picker can look frozen until all are ready. Wait, or choose about 10 at a time.
- **Mobile data can get in the way.** An Android phone joined to the hotspot may send its browser traffic over mobile data instead. Turn mobile data off if the page won't load. The Air Share app itself uses the Wi-Fi directly.
