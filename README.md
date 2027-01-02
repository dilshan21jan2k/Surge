<div align="center">

<img src="docs/pictures/icon.png" width="112" alt="">

# Surge

**A fast, good-looking download manager for Windows and Android.**<br>
Files, torrents, videos and music in one list.<br>
Free and open source. No ads, no accounts, no tracking.

<a href="https://github.com/dilshan21jan2k/Surge/releases/latest/download/SurgeSetup.exe"><img src="docs/pictures/get-windows.png" width="292" alt="Download for Windows"></a>
<a href="https://github.com/dilshan21jan2k/Surge/releases/latest/download/Surge.apk"><img src="docs/pictures/get-android.png" width="292" alt="Download for Android"></a>

Windows 10 and 11 (64-bit)<br>
Android 10 and newer

[What it does](#what-it-does) · [Windows](#surge-for-windows) · [Android](#surge-for-android) · [Questions](#questions) · [What's new](CHANGELOG.md)

<!-- The pictures are put together by tools/page_pictures.py, the moving ones by tools/page_films.py -->
<img src="docs/pictures/top.png" width="100%" alt="Surge for Windows, with the list of downloads and the details of one of them, and beside it the same two pages of Surge for Android">

</div>

## What it does

### From a link to a file

Copy the link of a file, a page, a video, a song or a post. Surge shows what can be saved from it, with qualities and sizes, and you pick what you want: the video, only its sound, or a few of the photos. It then fetches the file in several parts at the same time, up to 16 if the server allows it.

<p>
<picture>
  <source media="(max-width: 700px)" srcset="docs/pictures/film-link-phone.gif">
  <img src="docs/pictures/film-link.gif" width="100%" alt="A copied link is opened in Surge, on the PC and on the phone. Surge finds a video, 1440p is picked from the list of qualities, and the download runs until it is finished.">
</picture>
</p>

### It goes on where it stopped

The Wi-Fi drops, the battery dies, Windows restarts. Surge keeps what it already has and goes on from there as soon as it can. It never starts a download over without asking you.

<p>
<picture>
  <source media="(max-width: 700px)" srcset="docs/pictures/film-resume-phone.gif">
  <img src="docs/pictures/film-resume.gif" width="100%" alt="A download of 5.9 GB loses its connection at 62 percent. Surge waits for the network and then goes on from 62 percent.">
</picture>
</p>

### From the phone to the PC, half-finished

Started something big on the phone? Slide it to the right and move it to your PC. What is already downloaded goes along, through your own Wi-Fi and encrypted, and the PC only fetches the rest. It works in every direction: PC to phone, phone to phone, PC to PC.

To connect two devices, scan a code or type six digits. You do that once.

<p>
<picture>
  <source media="(max-width: 700px)" srcset="docs/pictures/film-move-phone.gif">
  <img src="docs/pictures/film-move.gif" width="100%" alt="A half-finished video is slid to the right on the phone and moved to the PC. It arrives there paused at 332 of 560 MB, is resumed, and only the rest is downloaded.">
</picture>
</p>

### Torrents, piece by piece

Open a magnet link or a `.torrent` file and choose the files you want. Every piece is checked when it arrives, and a damaged one is fetched again. The map shows which pieces you have. Sharing finished torrents is off until you turn it on.

<p>
<picture>
  <source media="(max-width: 700px)" srcset="docs/pictures/film-torrent-phone.gif">
  <img src="docs/pictures/film-torrent.gif" width="100%" alt="The map of a torrent's pieces fills up while it downloads, until all 987 are there.">
</picture>
</p>

### In your colors

Light, dark or pure black. Surge takes the colors of your wallpaper if you like (on Android from version 12). On Windows you can also have your accent color, or one of seven quiet ones.

<img src="docs/pictures/looks.png" width="100%" alt="Surge for Windows and for Android in six different colors, from light to dark">

### And also

- **Many at once.** Paste a whole list of links. Surge works through them in a queue, as many at a time as you allow.
- **Music.** Songs get their title, artist and cover. M4A, Opus or MP3, in the quality you choose.
- **Posts with photos.** See all photos of a post and tick the ones you want.
- **Preview pictures.** Save the full-size picture of a video or song, too.
- **Schedule.** Start at night, stop in the morning.
- **Speed limit.** So that the others at home can still watch a film.
- **Files behind a login.** Give Surge the user name and password, or the cookies, for that download.
- **Trouble on the way.** If a server is busy, Surge tries again by itself.
- **Updates.** New versions are fetched in the background and installed when you say so.

---

## Surge for Windows

<p>
<picture>
  <source media="(max-width: 700px)" srcset="docs/pictures/windows-all-phone.png">
  <img src="docs/pictures/windows-all.png" width="100%" alt="Surge for Windows: the list of downloads, choosing photos of a post, a song with its cover in dark, the code that connects another device, downloads that start and stop at a set time, and a new version that is ready">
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
  <img src="docs/pictures/android-all.png" width="100%" alt="Surge for Android: the list of downloads, choosing photos of a post, a song with its cover in dark, the code that connects another device, downloads that start and stop at a set time, and a new version that is ready">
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

## Questions

<details>
<summary><b>Is it really free?</b></summary>
<br>

Yes. There is no paid version, no ads and no account, and all of its [source code](#build-it-yourself) is here.

</details>

<details>
<summary><b>Why does Windows or Android warn me about it?</b></summary>
<br>

Windows warns about programs without a paid certificate, and Android about apps that don't come from a store. Both say it about every such program, whatever it does. Each release lists the SHA-256 of its files, so you can check that yours is the real one: [on Windows](#install-on-windows), [on Android](#install-on-android).

</details>

<details>
<summary><b>Which sites does it work with?</b></summary>
<br>

Every direct link to a file, and the videos and music of more than a thousand sites, which Surge reads with the help of [yt-dlp](https://github.com/yt-dlp/yt-dlp). On other pages it looks for files itself. Sites change often, so Surge looks for a newer yt-dlp once a day.

It can't save what is copy-protected (DRM).

For a Spotify link, Surge reads the song's name and looks for the same song on YouTube Music.

</details>

<details>
<summary><b>Do I need something in my browser?</b></summary>
<br>

No. On Windows, copy a link and Surge offers to download it. On Android, use *Share* in your browser or app and choose Surge.

</details>

<details>
<summary><b>Where are my files?</b></summary>
<br>

In the folder *Surge* inside your *Downloads*. You can pick another one for each download, or for all of them in *Settings → Storage*.

</details>

<details>
<summary><b>A download stopped or failed. What now?</b></summary>
<br>

Open it: Surge says what went wrong. Most of the time *Resume* is enough, and it goes on from where it was. Some links only work for a few hours. Then get a new one from the site.

If it keeps failing, [report it](#found-a-problem-have-an-idea). That is how it gets fixed.

</details>

<details>
<summary><b>A video site thinks I'm a robot.</b></summary>
<br>

Some sites do that when many requests come from the same connection. Try again later or from another network, and turn your VPN off if you use one.

</details>

<details>
<summary><b>Why isn't it faster?</b></summary>
<br>

Surge can't be faster than your connection or the server. Some servers give every visitor the same small share, and more connections help there. Others allow only one. Look at *Connections* in the details of the download, and check in *Settings → Network* that no speed limit is set.

</details>

<details>
<summary><b>My two devices don't find each other.</b></summary>
<br>

- Both have to be in the same Wi-Fi or home network, with Surge open.
- Networks for guests, and those in hotels and schools, often keep devices apart. There it can't work.
- Windows may ask whether Surge may use the network. Allow it.
- Turn off a VPN on either side.
- Try it the other way round: let the other device show its code.

</details>

<details>
<summary><b>Is there a version for Mac, iPhone or Linux?</b></summary>
<br>

No, only for Windows 10 and 11 (64-bit) and for Android 10 and newer.

</details>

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
