Desktop port of CloudStream for macOS and Windows. Test build: the installers aren't signed yet.

## Which file to download

| Your computer | File |
|---|---|
| Mac with Apple silicon (M1 or newer) | `CloudStream-…-macos-arm64.dmg` |
| Mac with Intel | `CloudStream-…-macos-x64.dmg` |
| Windows PC (most) | `CloudStream-…-windows-x64.msi` |
| Windows on ARM (Snapdragon / Surface Pro X) | `CloudStream-…-windows-arm64.msi` |

Java is included. Install **[VLC](https://www.videolan.org/vlc/)** (64-bit on Windows) for the in-app player; without it, videos open in an external player.

## Installing

**macOS:** open the `.dmg`, drag CloudStream into Applications. The first launch is blocked because the app isn't notarized: right-click CloudStream → **Open** → **Open**, or run `xattr -dr com.apple.quarantine /Applications/CloudStream.app`.

**Windows:** run the `.msi`. SmartScreen shows "Windows protected your PC": click **More info** → **Run anyway**.

Then add extensions: the app provides no video sources by itself. Quick start: **Extensions** → **Add repository** → the official repository (one click), or paste `https://raw.githubusercontent.com/recloudstream/extensions/master/repo.json`, and install YouTube or Internet Archive.

Checksums are in `SHA256SUMS.txt`. Report problems in this repository's Issues, with your OS and the file you installed.
