# How much REA can do for the CloudStream desktop port

Based on phase 1 (2027-01-01), using REA 7.2.0 through its `rea` CLI and the
`reverse-engineer-anything` skill. REA's MCP tools weren't loaded in this session (they
need a Claude Code restart), but the CLI has the same commands.

## Short answer

REA played a **supporting role**. It did two things well in phase 1: scanning extension
bytecode for Android dependencies, and independently checking that DEX→JAR conversion didn't
drop classes. The core work (converting DEX, loading it, writing the shim, finding the real
bugs) was done with dex2jar, `javap`, Gradle and the JVM, because REA has no tools for
JVM bytecode or for running JVM code.

Its value grows with two optional add-ons, both needing your go-ahead: its **JADX engine**
(to decompile extension code when something breaks) and its **ADB tools** (for the UI
reference screenshots you agreed to).

## What REA actually did

| Task | REA command | Result | Evidence |
|---|---|---|---|
| Inventory a `.cs3` | `inspect-artifact` | ZIP with 2 members, SHA-256 `54f3de56…` | `ev_f1c237e3…` |
| Check the conversion lost nothing | `inspect-artifact` on the JAR + `inspect-file-strings` on the DEX | 33 of 33 classes present in the converted JAR | `ev_b9d331b4…` (DEX) |
| Cross-check the loader's cache key | `inspect-file-strings` | REA's DEX SHA-256 `b77e9c34…` matched the loader's cache filename | same |
| Bytecode-level Android scan | `inspect-file-strings --detail complete` on 79 DEX files (about 23 s) | 68/74 third-party extensions extend Android's `Plugin`; found `SharedPreferences`, `DataStore` and `CloudStreamApp` use the source scan missed | one Evidence ID per DEX in `thirdparty-scan.json` |
| Install and verify itself | `rea setup`, `rea doctor` | Registered in Claude Code, skill installed, healthy | |

The bytecode scan is where REA helped most. Because it reads the shipped DEX rather than
source, it works on extensions whose source isn't public, and it caught dependencies that
reach the extension through inlined library code. A source-import scan can't see those.
Script: `port/tools/rea_dex_scan.py`.

## What REA couldn't do here, and what did it instead

| Need | Why REA didn't cover it | Used instead |
|---|---|---|
| Convert DEX to JVM bytecode | Not an REA feature | dex2jar 2.4.39 |
| Exact method signatures for the shim | REA's Android tools read APK/DEX through JADX (not installed); it has no `.class`/JAR member tool (its managed-code tools are for .NET) | `javap -c` on converted JARs |
| Run extensions and find runtime failures | REA's runtime tools cover native processes, browsers and Electron, not a JVM class loader | Gradle `pluginSmokeTest` |
| Find the three real bugs (NewPipe init, dex2jar renaming `constructor-impl`, Dailymotion JSON) | These only showed up at runtime | Smoke test output |

## What the add-ons would unlock

**JADX engine (needs your OK to download).** REA's setup check names it: the
`jadx-headless-mcp` 0.8.0 JAR from GitHub, pinned to SHA-256 `4b9a01c2…`. It needs Java 17+,
which is now installed. With it, REA can:
- decompile any extension method (`inspect-android-method`). For example, to see why a
  popup helper calls `getSharedPreferences`, or what a failing scraper expects.
- list a class's members (`inspect-android-class`). That could replace `javap` for shim
  signatures and works directly on the DEX.
- trace incoming references (`trace_android_references`, MCP only, so after a restart), to tell whether an Android API is
  only on a settings path or on the search/play path.

This matters most for the remaining 9 extensions and for phase 4 (WebView and accounts).

**ADB tools (no download; `adb` is already installed).** `list-adb-devices`,
`capture-adb-screen`, `list-adb-packages` and `list-adb-directory` can:
- take the Android reference screenshots for matching the Compose UI
- pull real installed `.cs3` files from your phone for more loader tests
- read CloudStream's installed version and package details

These need your phone connected with USB debugging turned on.

**MCP tools after a restart.** The same capabilities, plus retained Evidence across calls
and paging of large results. This is more convenient, but it adds no new engine.

## Where REA fits in later phases

| Phase | REA's likely role |
|---|---|
| 2. Player | Small: the player is new desktop code |
| 3. UI | Medium: ADB screenshots, plus APK resource decoding (`decode-android-resources`, which also needs apktool) for layouts, strings and icons |
| 4. WebView + accounts | Medium-high with JADX: decompile how extensions and the app drive WebView and OAuth |
| 5. Packaging | Small but useful: `audit-release-exposure` and `inspect-binary-hardening` on the built `.app`/`.msi` |
