<div align="center">

<img src="docs/pictures/icon.png" width="112" alt="">

# Surge

**A fast, good-looking download manager for Windows and Android.**<br>
Files, torrents, videos and music in one list. No ads, no accounts, no tracking.

<a href="https://github.com/dilshan21jan2k/Surge/releases/latest/download/SurgeSetup.exe"><img src="docs/pictures/get-windows.png" width="292" alt="Download for Windows"></a>
<a href="https://github.com/dilshan21jan2k/Surge/releases/latest/download/Surge.apk"><img src="docs/pictures/get-android.png" width="292" alt="Download for Android"></a>

Windows 10 and 11 (64-bit)<br>
Android 10 and newer

[Windows](#surge-for-windows) · [Android](#surge-for-android) · [All versions](https://github.com/dilshan21jan2k/Surge/releases) · [What's new](CHANGELOG.md)

<!-- The pictures are put together by tools/page_pictures.py -->
<img src="docs/pictures/top.png" width="100%" alt="Surge for Windows, with the list of downloads and the details of one of them, and beside it the same two pages of Surge for Android">

</div>

## What it does

**Downloads that finish**
- Splits a file into parts and fetches them over several connections at once.
- Goes on where it stopped: after a lost connection, a restart or a crash. Surge never starts a download over without asking.
- Tries again by itself when a server is busy or the network is gone.
- Has a queue, a speed limit, and a schedule that starts and stops downloads.

**Torrents**
- Magnet links and `.torrent` files, with a choice of the files inside.
- Checks every piece, and repairs what is damaged.
- You decide how long finished torrents are shared.

**Videos and music**
- Paste the link of a page, and Surge shows what can be saved from it: qualities, sizes, or the sound alone.
- Finds the photos of a post too, and you pick the ones you want.
- Songs get their title, artist and cover.
- Keeps the full-size preview picture too, if you want it.

**Between your devices**
- Moves a download to another device in the same Wi-Fi: from PC to phone and back, between two PCs or between two phones.
- A half-finished one goes on there from where it was, and nothing is fetched twice. On the PC it waits, paused, until you resume it.
- Connect two devices once, with a code to scan or six digits to type. From then on they find each other.
- Goes straight through your own network, encrypted. Nothing passes through the internet.

**Colors and updates**
- Material You, light or dark, in the colors of your wallpaper if you like.
- Updates itself: new versions are fetched in the background, and installed when you say so.

---

## Surge for Windows

<p>
<picture>
  <source media="(max-width: 700px)" srcset="docs/pictures/windows-all-phone.png">
  <img src="docs/pictures/windows-all.png" width="100%" alt="Surge for Windows: the list of downloads, the details of one of them, choosing the quality of a video, the pieces of a torrent, a song with its cover in dark, and a new version that is ready">
</picture>
</p>

- Offers to download a link you copied. You can switch that off.
- Magnet links and `.torrent` files open in Surge with a click.
- Keeps the computer awake while something downloads, and can turn it off after the last download.

### Install on Windows

1. Download **[SurgeSetup.exe](https://github.com/dilshan21jan2k/Surge/releases/latest/download/SurgeSetup.exe)** and open it. It installs for your account only and needs no administrator.
2. Windows may show *"Windows protected your PC"*, because Surge isn't signed with a paid certificate. If you downloaded it from this page, choose **More info**, then **Run anyway**.

<details>
<summary>Is it the real file?</summary>
<br>

Every [release](https://github.com/dilshan21jan2k/Surge/releases/latest) lists the SHA-256 of its files. Compare it with:

```powershell
Get-FileHash .\SurgeSetup.exe
```

</details>

---

## Surge for Android

<p>
<picture>
  <source media="(max-width: 700px)" srcset="docs/pictures/android-all-phone.png">
  <img src="docs/pictures/android-all.png" width="100%" alt="Surge for Android: the list of downloads, the details of one of them, choosing the quality of a video, the pieces of a torrent, a song with its cover in dark, and a new version that is ready">
</picture>
</p>

- Share a link with Surge from any app, and it shows what can be saved.
- Downloads go on with the screen off, all night if they have to.
- Can wait for Wi-Fi, so that nothing uses up your mobile data.

### Install on Android

1. On your phone, download **[Surge.apk](https://github.com/dilshan21jan2k/Surge/releases/latest/download/Surge.apk)** and open it.
2. Android asks whether your browser may install apps, because Surge doesn't come from a store. Allow it, go back, and choose **Install**. Play Protect may add that it doesn't know the app.

<details>
<summary>Is it the real file?</summary>
<br>

Every [release](https://github.com/dilshan21jan2k/Surge/releases/latest) lists the SHA-256 of its files. `Surge.apk` is also always signed with the same key, and Android refuses an update that isn't. The SHA-256 of its certificate:

```
d2393b40757c60205cc2752e71dee94a2935710cb9497815705119db1eb6d452
```

</details>

---

## Found a problem? Have an idea?

- **[Report a problem](https://github.com/dilshan21jan2k/Surge/issues/new?template=problem.yml)**. The easiest way is inside Surge: right-click a failed download (on Android: open it and tap ⋮) and choose *Report problem*, or open *Settings → About → Creator*. The form is filled in for you, without links, file names or folders.
- **[Suggest an idea](https://github.com/dilshan21jan2k/Surge/issues/new?template=idea.yml)**

You need a free GitHub account for that, and everybody can read what you write. Please leave out private links and passwords.

## Privacy

Surge has no ads, no analytics and no accounts, and collects nothing about you. [What it connects to, and why](PRIVACY.md).

## Please use it fairly

Surge is a tool. Only download what you are allowed to: your own files, free and open works, and what the owner or the law of your country lets you save. Surge doesn't get around copy protection (DRM). It isn't connected to any of the sites it can read.

## Build it yourself

Both apps are written in Kotlin with Compose. For Windows, the parts in C and C++ are in [`windows/native`](windows/native) and [`windows/tools`](windows/tools), with the scripts that build them.

<details>
<summary><b>Windows</b></summary>
<br>

You need Java 21 and Gradle 8.14, on Windows or Linux.

```sh
cd windows
gradle start    # opens Surge
gradle test     # runs the tests
```

[`windows/tools/windows_package.sh`](windows/tools/windows_package.sh) makes the installer. It runs on Linux and says at its top what it needs.

</details>

<details>
<summary><b>Android</b></summary>
<br>

You need Java 17 or newer and the [Android SDK](https://developer.android.com/studio) (`ANDROID_HOME` says where it is), or simply open the folder in Android Studio.

```sh
cd android
./gradlew assembleDebug    # the app: app/build/outputs/apk/debug
./gradlew test             # runs the tests (on Linux, with Python 3 and ffmpeg)
```

An app you built yourself is signed with your own key, so it can't take the place of one from this page: remove that one first. The scripts that build the compiled parts are in [`android/tools`](android/tools).

</details>

## License

Surge is free software under the [GNU General Public License 3](LICENSE): you may use, study, change and share it, and what you make out of it has to stay just as free. The portrait of its creator is not part of that and may not be reused. Surge is built on the [work of many others](THIRD-PARTY.md).

<div align="center"><br>Made by <a href="https://github.com/dilshan21jan2k">Dilshan Karunarathne</a></div>
