# CloudStream Native: desktop port for macOS and Windows

This repository is a native desktop port of [CloudStream](https://github.com/recloudstream/cloudstream)
for **macOS** and **Windows**. It runs the same CloudStream extensions (`.cs3`) as the Android app,
with a desktop interface and a built-in video player. It keeps upstream's full history and is
licensed under [GPL-3.0](LICENSE), like upstream.

> **Status: early.** Browsing, search, library, downloads, extensions and playback work.
> Account sync is not ported yet (see [What works](#desktop_status)).

**⚠️ The app provides no video sources by itself; you add them by installing extensions.**

## Desktop port contents
+ [What the port adds](#desktop_adds)
+ [Using it on macOS](#desktop_mac)
+ [Using it on Windows](#desktop_windows)
+ [Adding extensions](#desktop_extensions)
+ [The player](#desktop_player)
+ [What works, and what doesn't yet](#desktop_status)
+ [Building from source](#desktop_build)
+ [Contributing](#desktop_contributing)

<a id="desktop_adds"></a>

## What the port adds

+ **Desktop app** (`desktopApp/`): Home (Continue watching, then each provider's home page, remembered), Search (all
  providers at once, with recent searches), Library (bookmarks by status: Watching, Plan to watch,
  On hold, Dropped, Completed), title details with seasons, episodes and resume progress,
  Extensions, and Settings. Built with
  Compose Multiplatform on the JVM, reusing upstream's shared code.
+ **Extension loader**: installs extensions from any CloudStream repository (URL, `cloudstreamrepo://`
  link or short code), converts their Android code for the desktop once and caches it, with
  install, update and delete. Extensions that need Android-only features show why they can't run.
+ **Android compatibility layer** (`androidShim/`): desktop stand-ins for the Android classes
  extensions call.
+ **In-app player** on libVLC, bundled in the installers: source picker, subtitles with sync, audio tracks, speed, resize,
  next episode, resume, and a preferred resolution (1080p by default).
+ **External players**: any source can be opened in VLC, IINA or mpv, or its link copied.
+ **App icon** matching the Android app, and self-contained installers for macOS (`.dmg`) and
  Windows (`.msi`): Java and libVLC are included, so nothing else needs installing.

<a id="desktop_mac"></a>

## Using it on macOS

Requirements: a Mac with Apple silicon (M1 or newer) or Intel. Nothing else: Java and the video
player engine are bundled.

1. Download from this repository's
   [Releases](https://github.com/dasanik2001/CloudStreamNativePort/releases):
   `CloudStream-<version>-macos-arm64.dmg` for Apple silicon, `…-macos-x64.dmg` for Intel.
2. Open the `.dmg` and drag **CloudStream** into **Applications**.
3. The app isn't signed with an Apple Developer ID yet, so the first launch is blocked by
   Gatekeeper. Either right-click **CloudStream** in Applications → **Open** → **Open**, or run:
   ```bash
   xattr -dr com.apple.quarantine /Applications/CloudStream.app
   ```
4. Add a repository and install extensions (see [Adding extensions](#desktop_extensions)).

<a id="desktop_windows"></a>

## Using it on Windows

Requirements: Windows 10 or 11, 64-bit (x64 or ARM64). Nothing else: Java and the video player
engine are bundled.

1. Download from this repository's
   [Releases](https://github.com/dasanik2001/CloudStreamNativePort/releases):
   `CloudStream-<version>-windows-x64.msi` for most PCs, `…-windows-arm64.msi` for Windows on ARM
   (Snapdragon, Surface Pro X).
2. Run it. It isn't code-signed yet, so SmartScreen shows "Windows protected your PC": click
   **More info** → **Run anyway**.
3. Add a repository and install extensions (see [Adding extensions](#desktop_extensions)).

**Run from source instead:** install a 64-bit JDK 17 or newer (for example
[Eclipse Temurin](https://adoptium.net/)) and [Git](https://git-scm.com/), then in PowerShell:
```powershell
git clone https://github.com/dasanik2001/CloudStreamNativePort.git
cd CloudStreamNativePort
.\gradlew.bat :desktopApp:run
```

Running from source uses an installed VLC (64-bit) for the player. The Windows installers haven't
been tested on a Windows machine yet; reports are welcome.

<a id="desktop_extensions"></a>

## Adding extensions

**Quick start:** add the official CloudStream extensions repository. It's offered as a one-click
option in **Extensions → Add repository**, or paste:

```
https://raw.githubusercontent.com/recloudstream/extensions/master/repo.json
```

It includes YouTube, Internet Archive, LibriVox and other legal sources. To add any repository:

1. Open **Extensions** → **Add repository**.
2. Paste a repository URL (a `repo.json` link), a `cloudstreamrepo://` link or a short code. The
   official repository is available as a one-click option.
3. Open the repository and **Install** the extensions you want. Each shows **Active**, or the reason
   it can't run on desktop.
4. Go to **Home** or **Search**.

App data (extensions, settings, watch progress) is stored in `~/.cloudstream-desktop`
(`C:\Users\<you>\.cloudstream-desktop` on Windows).

<a id="desktop_player"></a>

## The player

+ Starts the best source once links load, and skips dead sources automatically.
+ **Preferred resolution** (default **1080p**, set in Settings): the Sources list shows only that
  resolution, with chips to switch to others or All. Auto-play uses it first, then the nearest lower,
  then higher resolutions.
+ **Sources** panel: switch source, **Open in VLC/IINA/mpv**, **Copy link**.
+ **Subtitles** from the extension, the video or a file, with sync delay; audio tracks; speed
  0.25–2×; Fit/Zoom/Stretch; next episode; resume where you left off.

| Key | Action |
|---|---|
| Space / K | Play or pause |
| ← / → (J / L) | Back or forward 10 s |
| ↑ / ↓ | Volume |
| M | Mute |
| F | Full screen |
| Z / X | Subtitle delay −/+ 0.1 s |
| R | Fit / Zoom / Stretch |
| N | Next episode |
| Esc | Back |

<a id="desktop_status"></a>

## What works, and what doesn't yet

| Works | Not yet |
|---|---|
| Home, Search with history, Details, resume progress | Subscriptions |
| Library and bookmarks, Continue watching on Home | DASH and torrent downloads |
| Downloads (direct files and HLS), played offline | |
| Installing, updating, deleting extensions | |
| In-app player and external players | Account sync (Simkl, AniList, MAL) |
| macOS `.dmg` (Apple silicon, Intel) with bundled libVLC | Signed and notarized installers |
| Windows `.msi` (x64, ARM64), untested on Windows | Extensions that need a WebView or Android UI |

About 90% of the extensions tested (71 of 79) load on desktop.

<a id="desktop_build"></a>

## Building from source

You need a JDK 17 or newer. No Android SDK is needed.

```bash
./gradlew :desktopApp:run                          # run the app
./gradlew :androidShim:jvmTest :desktopApp:jvmTest # unit tests
./gradlew :desktopApp:packageDmg                   # macOS installer (on a Mac)
.\gradlew.bat :desktopApp:packageMsi               # Windows installer (on Windows, needs WiX 3)
```

Installers are built for the machine's own architecture and can't be cross-built. To bundle
libVLC as the release workflow does, run `port/tools/fetch-vlc.sh macos-arm64` (or `macos-x64`,
`windows-x64`, `windows-arm64`) before packaging; without it, the app uses an installed VLC. With a Homebrew
JDK, add `-Pcompose.desktop.packaging.checkJdkVendor=false` when packaging. Details, smoke tests
and architecture notes are in [`port/README.md`](port/README.md).

<a id="desktop_contributing"></a>

## Contributing

Contributions go through pull requests from a fork; `main` doesn't accept direct pushes. See
[CONTRIBUTING.md](CONTRIBUTING.md). Please report desktop issues in this repository, not upstream.

---

# Upstream CloudStream README

The rest of this file is upstream's README for the Android app. Its links point to upstream.

**⚠️ Warning (Android app): By default, this app doesn't provide any video sources; you have to install extensions to add functionality to the app.**
<p align="left"><a href="https://github.com/recloudstream/cloudstream/releases/download/pre-release/app-prerelease-release.apk"><img src=".github/images/download-cloudstream-pre.png" alt="Download Cloudstream Pre-Release" width=430/></a></p>

[![Discord](https://invidget.switchblade.xyz/5Hus6fM)](https://discord.gg/5Hus6fM)


## Table of Contents: 
+ [About Us:](#about_us)
+ [Installation Steps:](#install_rules)
+ [Contributing:](#contributing)
+ [Issues:](#issues)
  + [Bugs Reports:](#bug_report)
  + [Enhancement:](#enhancment)
+ [Extension Development:](#extensions)
+ [Language Support:](#languages)
+ [Further Sources](#contact_and_sources)


<a id="about_us"></a>

## About us: 

**CloudStream is a media center that prioritizes and emphasizes complete freedom and flexibility for users and developers.** 

CloudStream is an extension-based multimedia player with tracking support. There are extensions to view videos from: 

+ [Librevox (audio-books)](https://librivox.org/) 
+ [Youtube](https://www.youtube.com/)
+ [Twitch](https://www.twitch.tv/)
+ [iptv-org (A collection of publicly available IPTV (Internet Protocol television) channels from all over the world.)](https://github.com/iptv-org/iptv) 
+ [nginx](https://nginx.org/)
+ And more... 


**Please don't create illegal extensions or use any that host any copyrighted media.** For more details about our stance on the DMCA and EUCD, you can read about it on our organization: [reCloudStream](https://github.com/recloudstream)

#### Important Copyright Note: 

Our documentation is unmaintained and open to contributions; therefore, apps and sources, extensions in recommended sources, and recommended apps are not officially moderated or endorsed by CloudStream; if you or another copyright owner identify an extension that breaches your copyright, please let us know. 


#### Features:
+ **AdFree**, No ads whatsoever
+ No tracking/analytics
+ Bookmarks
+ Phone and TV support
+ Chromecast
+ Extension system for personal customization


<a id="install_rules"></a>

## Installation: 

Our documentation provides the steps to install and configure CloudStream for your streaming needs.

[Getting Started With CloudStream:](https://recloudstream.github.io/csdocs/)

<a id="contributing"></a>

## Contributing:
We **happily** accept any contributions to our project. To find out where you can start contributing towards the project, please look [at our issues tab](https://github.com/recloudstream/cloudstream/issues)



<a id="issues"></a> 
 
### Issues: 
While we **actively** accept issues and pull requests, we do require you fill out an [template](https://github.com/recloudstream/cloudstream/issues/new/choose) for issues. These include the following:

<a id="bug_report"></a>

- [Bug Report Template: ](https://github.com/recloudstream/cloudstream/issues/new?assignees=&labels=bug&projects=&template=application-bug.yml)
  - For bug reports, we want as much info as possible, including your downloaded version of CloudeStream, device and updated version (if possible, current API),
    expected behavior of the program, and the actual behavior that the program did, most importantly we require clear, reproducible steps of the bug. If your bug can't be       reproduced, it is unlikely we'll work on your issue.
    
<a id="enhancment"></a>
  
- [Feature Request Template: ](https://github.com/recloudstream/cloudstream/issues/new?assignees=&labels=enhancement&projects=&template=feature-request.yml)
  - Before adding a feature request, please check to see if a feature request already has been requested.  


### Extensions:
 
**Further details on creating extensions for CloudStream are found in our documentation.**

[Guide: For Extension Developers](https://recloudstream.github.io/csdocs/devs/gettingstarted/) 

<a id="contact_and_sources"></a>

## Further Sources: 

As well as providing clear install steps, our [website](https://dweb.link/ipns/cloudstream.on.fleek.co/) includes a wide variety of other tools, such as: 
- [Troubleshooting](https://recloudstream.github.io/csdocs/troubleshooting/)
- [Further CloudStream Repositories](https://recloudstream.github.io/csdocs/repositories/) 
- Set-Up for other devices, such as:
  - [Android TV](https://recloudstream.github.io/csdocs/other-devices/tv/)
  - [Windows](https://recloudstream.github.io/csdocs/other-devices/windows/)
  - [Linux](https://recloudstream.github.io/csdocs/other-devices/linux/)
- And more...

<a id="languages"> </a>  

### Supported languages:

Even if you can't contribute to the code or documentation, we always look for those who can contribute to translation and language support. Your contribution is exceptionally appreciated; you can check our translation from the figure below. 

<a href="https://hosted.weblate.org/engage/cloudstream/">
  <img src="https://hosted.weblate.org/widgets/cloudstream/-/app/multi-auto.svg" alt="Translation status" />
</a>
