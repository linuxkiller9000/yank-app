# yank

yank started as a desktop audio downloader and now has a phone app. Both live here.

- `desktop/` - yank's original desktop app: PyQt6, downloads audio from YouTube and Spotify links, with a queue, history and themes. Unmodified copy of the code as it stands upstream; `desktop/README.md` has its install and run steps.
- `android/` - Yank for Android: audio and video from one link, downloads that keep running when you leave the app, clipboard and share-sheet link capture, and an update check that reads this repository's releases.

## What it looks like

<img src="docs/screenshots/queue-light.png" width="250" alt="Queue in the light theme"> <img src="docs/screenshots/queue-dark.png" width="250" alt="Queue in the dark theme"> <img src="docs/screenshots/settings-dark.png" width="250" alt="Preferences">

## Build the Android app

Needs JDK 17, the Android SDK with platform 34 and build-tools 34.0.0, and Gradle 8.7.

Debug build, no signing setup needed:

    cd android
    gradle assembleDebug

That installs alongside as `com.linuxkiller9000.yank.debug`, so it will not overwrite a release install.

Release build, signed with the app's release key. The keystore is never in the repo; the build reads it from the environment:

    export YANK_KEYSTORE=/path/to/yank-release.jks
    export YANK_STORE_PASS_FILE=/path/to/store.pass   # file holding the store password
    export YANK_KEY_ALIAS=yank                        # optional, this is the default
    cd android
    gradle assembleRelease

The APKs land in `android/app/build/outputs/apk/release/`, split per ABI: `arm64-v8a` for any recent phone, `armeabi-v7a` for older 32-bit devices.

## Releases

Releases are published from this repository, and the app's update check reads this repository's releases. Publish a release here and phones running the app will see it; nothing else needs changing.

Both the desktop code and the Android app are GPLv3, because the Android app bundles youtubedl-android.
