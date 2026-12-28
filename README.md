# Sloth TV

An open source TV player for Android TV, such as the Nvidia Shield. It also works by touch on tablets (tried on one Onn tablet). It plays **your own** playlists (M3U or Xtream
Codes). **No channels, playlists or subscriptions are included**, and none are provided. Only add services you have the
right to use.

## Features
TV guide, favorites, search, multiview and picture-in-picture, recording (including series), reminders, live rewind,
catch-up, movies and TV shows, parental controls, encrypted backups, and SLOTH, an optional assistant that uses your
own AI key (Gemini, OpenAI or Anthropic).

## Download the app
No computer needed. On your TV:
1. Install **Downloader** (by AFTVnews) from the Play Store.
2. In Downloader, enter the code **5627541**, or this address:
   `https://github.com/onebaldegg/Sloth-TV-Public/releases/latest/download/SlothTV-app.slothtv.player.apk`
3. When Android asks, allow Downloader to install unknown apps, then choose **Install**.

The address always gives the newest version.

## Build it
You need Android Studio or the Android SDK, and **JDK 21**. Keep the folder outside OneDrive or other synced folders.

```bash
git clone https://github.com/onebaldegg/Sloth-TV-Public.git
cd Sloth-TV-Public
./gradlew assembleRelease        # Windows: .\gradlew assembleRelease
```

If you build without Android Studio, create a `local.properties` file containing `sdk.dir=<path to your Android SDK>`.
The APK is written to `app/build/outputs/apk/release/`. It is signed with your own computer's debug key, which suits
personal use. Keep that key: an update signed with another key cannot install over the app.

## Install on the TV
Turn on Developer options and network debugging on the TV, then:

```bash
adb connect <tv-ip>:5555
adb install -r app/build/outputs/apk/release/app-release.apk
```

## Make it yours
Change anything you like. To run your version beside another one, change `applicationId` in `app/build.gradle.kts`.
Unit tests: `./gradlew testDebugUnitTest`.

This repository is not open to direct changes. Fork it to make your own version.

## Privacy
Logins and keys are stored encrypted on your TV. The app connects to your playlist provider, to public channel-logo
lists on GitHub, to the public guide (EPG) files listed in Settings, and, only if you set up SLOTH, to the AI service
you chose.

## Updates
The app can tell you when a newer version is released and install it without losing your settings. The installer from
this project's [Releases](https://github.com/onebaldegg/Sloth-TV-Public/releases) page does this. A copy you build
yourself is signed with your own key, so it does not check; to give your version updates, set your repository and key
fingerprint in `app/src/main/java/com/example/livetv/update/Updater.kt`.

## License
[MIT](LICENSE). Provided as is, without warranty.
Dolby sound is decoded by FFmpeg (LGPL 2.1 or later): see [third_party/ffmpeg](third_party/ffmpeg/README.md).
