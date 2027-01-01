#!/usr/bin/env bash
# Downloads VideoLAN's official VLC build for one platform, checks its pinned SHA-256, and copies
# libVLC (libraries + plugins) to desktopApp/build/vlc-resources/common/vlc, which packaging
# bundles into the app. The app then needs no separately installed VLC.
#
#   port/tools/fetch-vlc.sh macos-arm64 | macos-x64 | windows-x64 | windows-arm64
#
# Layout written (what vlcj's discovery expects):
#   macOS:   vlc/lib/libvlc.dylib, libvlccore.dylib   and   vlc/plugins/
#   Windows: vlc/lib/libvlc.dll, libvlccore.dll       and   vlc/lib/plugins/
set -euo pipefail

VERSION=3.0.24
# VideoLAN's own server first, then official mirrors; the pinned SHA-256 below is what makes any
# of them trustworthy. (GitHub's runners sometimes can't resolve download.videolan.org.)
MIRRORS=(
  "https://download.videolan.org/pub/videolan/vlc"
  "https://get.videolan.org/vlc"
  "https://ftp.osuosl.org/pub/videolan/vlc"
  "https://mirror.init7.net/videolan/vlc"
  "https://ftp.fau.de/videolan/vlc"
  "https://mirrors.ocf.berkeley.edu/videolan-ftp/vlc"
)
target="${1:?target: macos-arm64 | macos-x64 | windows-x64 | windows-arm64}"

case "$target" in
  macos-arm64)   file="macosx/vlc-$VERSION-arm64.dmg";      sha=64a89d93cdd30b0e97131743e246373db82d6826ea882d265d46d74b136da2b7 ;;
  macos-x64)     file="macosx/vlc-$VERSION-intel64.dmg";    sha=1ef6c903e2dc026d4e58ddf7b2a9ed0eb6f8caf80a9a9f46f96490340b962707 ;;
  windows-x64)   file="win64/vlc-$VERSION-win64.zip";       sha=fcf30850371ad10c9373cc4f0f4501e7dee49e3e9ae9f20c72fb2661a1ca6323 ;;
  windows-arm64) file="winarm64/vlc-$VERSION-winarm64.zip"; sha=f096226211f67f8e06e50cd0d6a948d842db128ff22a676dc1ca1cc6114baba5 ;;
  *) echo "unknown target: $target" >&2; exit 1 ;;
esac

root="$(cd "$(dirname "$0")/../.." && pwd)"
work="$root/desktopApp/build/vlc-download"
out="$root/desktopApp/build/vlc-resources/common/vlc"
mkdir -p "$work"
pkg="$work/$(basename "$file")"

if [ ! -f "$pkg" ]; then
  for m in "${MIRRORS[@]}"; do
    echo "Downloading $m/$VERSION/$file"
    if curl -fsSL --retry 2 --connect-timeout 20 -o "$pkg.part" "$m/$VERSION/$file"; then
      mv "$pkg.part" "$pkg"; break
    fi
    echo "  failed, trying the next mirror"
  done
  [ -f "$pkg" ] || { echo "Could not download $file from any mirror" >&2; exit 1; }
fi

actual=$( (command -v sha256sum >/dev/null && sha256sum "$pkg" || shasum -a 256 "$pkg") | cut -d' ' -f1)
if [ "$actual" != "$sha" ]; then
  echo "SHA-256 mismatch for $pkg: got $actual, expected $sha" >&2
  rm -f "$pkg"; exit 1
fi

rm -rf "$out"; mkdir -p "$out"
case "$target" in
  macos-*)
    mnt="$work/mnt"; mkdir -p "$mnt"
    hdiutil attach -quiet -nobrowse -readonly -mountpoint "$mnt" "$pkg"
    trap 'hdiutil detach -quiet "$mnt" || true' EXIT
    src="$mnt/VLC.app/Contents/MacOS"
    mkdir -p "$out/lib"
    cp -a "$src"/lib/*.dylib "$out/lib/"
    cp -a "$src/plugins" "$out/plugins"
    ;;
  windows-*)
    ex="$work/extract-$target"; rm -rf "$ex"; mkdir -p "$ex"
    # Git Bash on GitHub's Windows runners has no unzip; use 7-Zip or PowerShell there.
    if command -v unzip >/dev/null; then unzip -q "$pkg" -d "$ex"
    elif command -v 7z >/dev/null; then 7z x -y -bd -o"$ex" "$pkg" >/dev/null
    else powershell.exe -NoProfile -Command "Expand-Archive -LiteralPath '$(cygpath -w "$pkg")' -DestinationPath '$(cygpath -w "$ex")' -Force"
    fi
    src="$(ls -d "$ex"/vlc-*)"
    mkdir -p "$out/lib"
    cp -a "$src"/libvlc.dll "$src"/libvlccore.dll "$out/lib/"
    cp -a "$src/plugins" "$out/lib/plugins"
    ;;
esac

# VLC's own license notices travel with the bundled copy.
cp "$root/port/tools/VLC-NOTICE.txt" "$out/"
echo "Bundled libVLC $VERSION for $target: $(du -sh "$out" | cut -f1) in $out"
