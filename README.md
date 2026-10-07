# Stroku Server

Android app that lets [Stroku](https://github.com/gabrielsmith1874/Stroku-Native-v2) on Roku play
torrent results without a debrid service. The phone downloads the torrent in order and serves it to
the Roku over Wi-Fi at Stremio streaming-server paths:

| Path | Response |
| --- | --- |
| `GET /status` | `{"app":"stroku-server","version":"..."}`; Stroku checks it before listing phone streams. |
| `GET/HEAD /{infoHash}/{fileIdx}?tr=...` | The file, with `Range` support. `fileIdx` `-1` picks the largest video. |

Port 11470. One torrent at a time; starting another or stopping the server deletes the downloaded data.

Real-Debrid stays the recommended way to use Stroku. This app is the fallback for people without it.

## Pairing with the Roku

1. Open Stroku on the Roku (its phone setup server listens on port 8324).
2. Start the server in the app, tap **Find Rokus on this Wi-Fi** (SSDP), then **Send**.
   The app posts `server=http://<phone>:11470` to `http://<roku>:8324/server`.
3. Without discovery, type the address shown in the app into Stroku under
   Settings > Player > Phone streaming.

## Build

Requirements: Android SDK (platform 36), JDK 17+ (Android Studio's `jbr` works).

```bash
./gradlew testDebugUnitTest assembleDebug
```

The APK is `app/build/outputs/apk/debug/app-debug.apk`.

## Release

1. Create a release key once and keep it, and its passwords, outside the repo. Losing it means
   users must uninstall before they can update.

   ```bash
   keytool -genkeypair -v -keystore stroku-server-release.jks -alias stroku-server -keyalg RSA -keysize 4096 -validity 10000
   ```

2. Create `keystore.properties` in the project root (ignored by git):

   ```properties
   storeFile=../stroku-server-release.jks
   storePassword=...
   keyAlias=stroku-server
   keyPassword=...
   ```

3. Bump `versionCode` and `versionName` in `app/build.gradle.kts`, then build:

   ```bash
   ./gradlew testDebugUnitTest assembleRelease
   ```

   The signed APK is `app/build/outputs/apk/release/app-release.apk`. Publish it on the Stroku website.

## Verified

On an Android 16 emulator (x86_64): `/status`, Range reads at the start and deep into a public-domain
torrent (Big Buck Bunny), progress in the app, and cleanup on Stop. Roku discovery and pairing need a
phone and a Roku on the same Wi-Fi and have not been tested on hardware.
