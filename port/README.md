# CloudStream desktop port: run, test, distribute

This folder is a checkout of [recloudstream/cloudstream](https://github.com/recloudstream/cloudstream)
on branch `desktop-plugin-loader`, plus the port work. Port docs live here in `port/`:

| File | What it is |
|---|---|
| [PORT_PLAN.md](PORT_PLAN.md) | The plan, phases, extension survey and phase 1 results |
| [REA_REPORT.md](REA_REPORT.md) | How much REA helped |
| [tools/](tools/) | Extension scanners (source-level and REA bytecode-level) |
| [test-extensions/](test-extensions/) | The 5 official `.cs3` extensions used by the smoke test |

What the port adds to upstream: `androidShim/` (new module), `desktopApp/src/jvmMain/.../plugins/`
(extension loader, runtime setup, smoke test), and `DownloaderTestImpl` moved from `app` into
`library/src/jvmCommonMain`.

## Current state

The app has Home (provider home pages), Search (all providers at once, with recent searches),
Library (bookmarks by status, in `library.json`), title Details with
seasons, episodes and resume progress, an in-app player, Extensions (add repositories, install,
update, delete) and a basic Settings page. Extensions and progress live in `~/.cloudstream-desktop/`.

**Player** (libVLC through vlcj): picks the best source once links load and skips dead ones
automatically; source list (with Open in VLC/IINA/mpv and Copy link), subtitles from the provider,
the video or a file, with sync delay; audio tracks; speed 0.25–2×; Fit/Zoom/Stretch; ±10 s;
next episode; full screen; resume. Shortcuts: Space play/pause, ←/→ 10 s, ↑/↓ volume, M mute,
F full screen, Z/X subtitle sync ±0.1 s, R resize, N next, Esc back.

The player uses libVLC. Installers bundle it: `port/tools/fetch-vlc.sh <target>` downloads
VideoLAN's official VLC 3.0.24 for the platform, checks its pinned SHA-256, and copies the libraries
and plugins to `desktopApp/build/vlc-resources/common/vlc`, which packaging puts in the app's
resources (`compose.application.resources.dir/vlc`). Then `./gradlew :desktopApp:vlcPluginCache`
writes libVLC's plugin cache (`plugins.dat`), which VideoLAN's downloads lack: without it libVLC
checks every plugin at each start (32 s on a Mac, 1.2 s with the cache). libVLC loads in the
background at launch, so the window never waits for it.

Playback goes through `StreamProxy`, a local server that reads ahead over 4 connections at once
(libVLC uses one): direct files in 1 MB Range pieces, up to 32 MB ahead of each read position;
HLS by rewriting playlists and fetching the next 6 segments in parallel. It also sends every
header a source needs (libVLC only sends Referer and User-Agent). Hosts without Range support
are redirected to libVLC directly. On a host limited to 2 MB/s per connection, 16 MB took 2.2 s
instead of 8.8 s. It is off by default (Settings → Buffering): on hosts that are slow to answer each
request, fetching in pieces was slower than libVLC's single connection. At startup a bundled copy wins; otherwise the
app uses an installed VLC, and without either, videos open in an external player. Bundling adds
about 40 MB to the `.dmg`. libVLC is LGPL-2.1+ (some plugins GPL-2.0+); its notice ships as
`vlc/VLC-NOTICE.txt`.

Downloads follow Android's download manager: direct files resume with HTTP Range and
reconnect on drops; HLS streams are fetched 3 segments at a time into one `.ts` file; DASH and
torrents are not supported. Files go to `~/Downloads/CloudStream/<show>/`, the list to
`downloads.json`, and finished ones play offline with their saved subtitle.

Not done yet: account sync (Simkl/AniList/MAL report "signed
out"), WebView-based sources. See PORT_PLAN.md.

## Requirements

- JDK 17 or newer. Homebrew's `openjdk@17` works for building and running; for packaging, see
  the note below.
- No Android SDK is needed for the desktop targets.

All commands run from the project root (the `CloudStreamNative` folder):

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
```

## Run

```bash
./gradlew :desktopApp:run
```

## Test

Shim unit tests:

```bash
./gradlew :androidShim:jvmTest
```

Extension smoke test (loads extensions, searches, opens the first playable item, gets links):

```bash
./gradlew :desktopApp:pluginSmokeTest -Pcs3="$PWD/port/test-extensions/YoutubeProvider.cs3,$PWD/port/test-extensions/InternetArchiveProvider.cs3" -Pquery="nasa apollo 11"
```

Add `-PloadOnly` to only check that extensions load, without contacting their sites.

Repository install path (what the Extensions screen does), in a throwaway home folder:

```bash
./gradlew :desktopApp:repoSmokeTest
```

Player engine (plays a real extension link; tries sources in order until one plays, then checks
seeking, speed and subtitle delay):

```bash
./gradlew :desktopApp:playerSmokeTest -Pcs3="$PWD/port/test-extensions/YoutubeProvider.cs3" -Pquery="nasa apollo 11"
```

## Package

### macOS (`.dmg`)

```bash
./gradlew :desktopApp:packageDmg -Pcompose.desktop.packaging.checkJdkVendor=false
```

Output: `desktopApp/build/compose/binaries/main/dmg/CloudStream-1.0.0.dmg` (about 91 MB, with its
own trimmed Java runtime, so users don't need Java). A copy and its SHA-256 are in `dist/`, which
git ignores.

- `checkJdkVendor=false` is needed only because Compose warns against Homebrew JDKs. The
  result was tested: the packaged app starts, and the extension loader works on the same runtime.
  Packaging with an Adoptium Temurin or Azul Zulu JDK 17 avoids the flag.
- **Architecture:** a build made on Apple silicon runs only on Apple silicon (`arm64`). Intel Macs
  need a build made on an Intel Mac or with an x64 JDK.
- **Signing:** the app is only ad-hoc signed and not notarized. On another Mac, Gatekeeper will
  block it; the user has to right-click → Open, or run
  `xattr -dr com.apple.quarantine /Applications/CloudStream.app`. For normal distribution you
  need an Apple Developer ID certificate and notarization (Compose's `macOS { signing {} notarization {} }`).

### Windows (`.msi`)

Must be built on Windows; `jpackage` can't cross-build.

```powershell
$env:JAVA_HOME="C:\Program Files\Eclipse Adoptium\jdk-17"   # any JDK 17+
.\gradlew.bat :desktopApp:packageMsi
```

jpackage on JDK 17 needs the [WiX Toolset 3](https://wixtoolset.org/docs/wix3/) on `PATH`.
Untested so far. Unsigned installers trigger Windows SmartScreen; a code-signing certificate
avoids that.

### Bundled Java modules

The packaged runtime includes only the modules listed in `desktopApp/build.gradle.kts`
(`modules(...)`). If an extension fails only in the packaged app with `NoClassDefFoundError`
for a `java.*`/`jdk.*` class, add its module there. Rerun
`./gradlew :desktopApp:suggestRuntimeModules -Pcompose.desktop.packaging.checkJdkVendor=false`
after adding dependencies.

## Distribution and the GPL

CloudStream is GPL-3.0, so any build you distribute must be GPL-3.0 too:

- ship or offer the complete corresponding source (this repository at the exact commit you built),
- keep `LICENSE` and the original copyright notices,
- state your changes (the git history on this branch does that once committed).

Extensions are downloaded by users from repositories they add; don't bundle third-party
extensions in the installer.
