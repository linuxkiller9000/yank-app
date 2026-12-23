# Yank for Android

Audio and video from one link: mp3, m4a, opus or flac at the quality you pick, or mp4 up to 2160p. Downloads keep running when you leave the app. Yank reads the clipboard for links when you open it, and takes links shared from other apps.

Built on yt-dlp through youtubedl-android, so it downloads the same way yank's desktop app does.

## Disclaimer

The app shows this once, at first launch, and it must be confirmed before anything is downloaded.
His words, exactly as written, and the English under them:

<div dir="rtl" lang="ar">

> تبرئة ذمة، انت تشهد بانك ستتحمل مسؤولية ما تقوم بتنزيلة عن طريق هذا التطبيق و الصانع يبرئ نفسه امام الله من اي موسيقى او اي شيء يغضب الله و ارجو الا تستعمل التطبيق في ما لا يرضي الله

</div>

<sub>Translation, in the same order and the same two halves:</sub>

> A disclaimer of liability: you bear witness that you will bear responsibility for what you download through this application, and the maker absolves himself before God of any music or anything that angers God, and I ask you not to use the application in what does not please God.

## What it looks like

<img src="docs/screenshots/queue-light.png" width="250" alt="Queue in the light theme"> <img src="docs/screenshots/queue-dark.png" width="250" alt="Queue in the dark theme"> <img src="docs/screenshots/settings-dark.png" width="250" alt="Preferences">

<sub>These are rendered layouts from the source, not screenshots taken on a phone. Real captures will replace them once the app has run on a device.</sub>

## Sites that need a login

Instagram, Vimeo and Reddit want a signed-in session. Preferences, then Sign in to a site, opens a browser for that site inside the app; Yank keeps the cookies it leaves behind and hands them to yt-dlp with `--cookies`. Your password is never stored. Signing in to a second site adds to the same cookie file.

## Build

Needs JDK 17 and the Android SDK with platform 34 and build-tools 34.0.0. The Gradle wrapper is included, so no separate Gradle install.

    ./gradlew assembleDebug

That installs alongside as `com.linuxkiller9000.yank.debug`, so it will not overwrite a release install.

Release build, signed with the app's release key. The keystore is never in the repo; the build reads it from the environment:

    export YANK_KEYSTORE=/path/to/yank-release.jks
    export YANK_STORE_PASS_FILE=/path/to/store.pass   # file holding the store password
    export YANK_KEY_ALIAS=yank                        # optional, this is the default
    ./gradlew assembleRelease

The APKs land in `app/build/outputs/apk/release/`, split per ABI: `arm64-v8a` for any recent phone, `armeabi-v7a` for older 32-bit devices.

## Releases

Releases are published from this repository, and the app's update check reads this repository's releases. Publish a release here and phones running the app will see it; nothing else needs changing.

## Licence

GNU General Public License v3.0. The full text is in [LICENSE](LICENSE).

The app bundles [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) (GPL-3.0), which is where the YouTube and SoundCloud extraction comes from, and the [aria2](https://github.com/aria2/aria2) downloader (GPL-2.0) as the transfer backend, packaged for Android by [aria2lib](https://github.com/devgianlu/aria2lib) (Apache-2.0). Yank for Android is GPLv3.

Prior work it learns from, credited rather than copied:

- [media_downloader](https://github.com/MSC72m/media_downloader) (GPL-3.0) - the shape of the per-site handlers, the cookie handoff from an embedded browser, and the format-selection rules for video with audio.
