# Desktop icons

Same artwork as the Android launcher icon: the three cloud paths and colours from
`app/src/main/res/drawable/ic_launcher_foreground.xml` on its black background
(`values/ic_launcher_background.xml`), cropped to the adaptive icon's visible 72×72 area and
placed on the macOS icon grid (824 px rounded square on a 1024 px canvas).

| File | Used for |
|---|---|
| `icon.svg` | Source, generated from the Android vector |
| `icon-linux.png` | 1024 px render; also copied to `src/jvmMain/resources/cloudstream-icon.png` for the window and Dock icon |
| `icon-mac.icns` | macOS app bundle (16–1024 px, via `iconutil`) |
| `icon-windows.ico` | Windows installer and exe (16–256 px PNG frames) |

If the Android icon changes, regenerate `icon.svg` from the vector, render it to a 1024 px PNG
(on macOS, `NSImage` reads SVG), then rebuild the `.icns` with `sips` + `iconutil` and the `.ico`.
