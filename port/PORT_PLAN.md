# CloudStream for macOS and Windows: port plan

Based on `recloudstream/cloudstream` at commit `f2ffe6a` (2027-01-01), now the root of this `CloudStreamNative` folder (this plan lives in `port/`).

## Where upstream already is

Upstream is partway through its own cross-platform migration ([COMPOSE.md](../COMPOSE.md)):

| Module | Kotlin | State |
|---|---|---|
| `app` | 276 files, ~79k lines | Legacy Android app (Views, MVVM, Media3 player). Everything users actually run. |
| `library` | 178 files, ~25k lines | Provider/extractor API. Already KMP: `android`, `jvm`, and `web` targets. |
| `shared` | 86 files, ~13k lines | New Compose Multiplatform UI + MVI viewmodels (home, extensions, settings). `android` + `jvm` targets. |
| `desktopApp` | 2 files, ~300 lines | Compose Desktop shell: window, theme, home screen. Packaging already set for `.dmg`, `.msi`, `.deb`. |

So a desktop app target exists, but it is a thin preview. The work is moving features out of `app` into `shared`/`library` and filling in desktop `actual`s.

Upstream rules to follow if contributing: MVI not MVVM, KMP-compatible libraries only (no new Java/Android-only deps), no lost features, and [AI-POLICY.md](../AI-POLICY.md): disclose AI use in PRs, test before submitting.

## Recommended approach

**Build on upstream's Compose Multiplatform + JVM desktop target, and contribute back, rather than hard-forking.**

- Same code runs on macOS and Windows (and Linux for free). Shipped as a normal `.dmg`/`.msi` with a bundled JRE via `jpackage`, so users don't install Java.
- A separate Swift/SwiftUI + WinUI pair would mean rewriting ~100k lines twice and losing the extension ecosystem (extensions are Kotlin/JVM code).
- Kotlin/Native for macOS is not viable today: `library` depends on JVM-only Jackson and OkHttp, and extensions are JVM bytecode.
- A private fork would drift fast from a very active upstream. Working on upstream's `desktopApp` keeps merges cheap. (GPL-3.0 allows either; a distributed fork must stay GPL-3.0 with source.)

"Native" here means native installers, windowing, menus, and file locations, not a non-JVM binary.

## The hard problems, in order of risk

### 1. Extensions (highest risk)
`PluginManager.loadPlugin` (`app/.../plugins/PluginManager.kt:598`) loads `.cs3` files with Android's `PathClassLoader`. `.cs3` files contain **DEX bytecode**, which a desktop JVM cannot load. Without extensions the app has no content.

Options:
- **a. JAR builds of extensions (preferred long-term).** Extend the extension Gradle plugin to also emit a JVM `.jar` and publish it in repo manifests; load with `URLClassLoader` on desktop. Needs buy-in from upstream and extension repo maintainers.
- **b. Convert DEX→JAR at install time** (dex2jar-style) as a bridge. Works for existing repos today, but fragile and breaks on extensions that touch Android APIs.
- Either way, extensions that import `android.*` (Context, WebView, SharedPreferences) need `library` to expose KMP replacements, and then extension updates.

#### Extension survey (2027-01-01)

Static scan of import statements in 115 extension modules from 5 public repos: `recloudstream/extensions` (5), `Kraptor123/Cs-Karma` (38), `hexated/cloudstream-extensions` (37, last updated 2022), `yonkou0/CloudStreamRepo` (30), `SaurabhKaperwan/CSX` (5). `phisher98/cloudstream-extensions-phisher` was checked but publishes only builds, no source. Rerun with `python3 -I port/tools/scan_extensions.py . <dir of cloned repos>` from the project root.

Key fact: the `Plugin` base class almost every extension extends lives in the Android-only `app` module and its entry point is `load(context: android.content.Context)`. `library` already has a platform-neutral `BasePlugin` with `load()`, but only the official repo's extensions are clean of Android.

| Group | Modules | What they touch | Works on desktop with |
|---|---|---|---|
| Pure library | 6 (5%) | Nothing Android. Includes all 5 official extensions. | DEX→JAR as-is |
| Entry point only | 43 (37%) | Only `Plugin` / `load(Context)` | A desktop `Plugin` + stub `Context` on the classpath |
| Trivial Android utils | 28 (24%) | Only `android.util.Log`, `Base64`, `net.Uri` | Small shim classes (map to `java.util.Base64`, `java.net.URI`, stdout logging) |
| WebView / Cloudflare | 21 (18%) | `android.webkit.*`, `CloudflareKiller`, `Handler`/`Looper` | The desktop WebView resolver (risk 3) behind shimmed APIs |
| Android UI | 17 (15%) | Settings dialogs (`AlertDialog`, `AppCompatActivity`, layouts, resources) | Stubs that no-op the dialogs, or extension rewrites |

Not counted in the UI group: all 30 `yonkou0` modules bundle the same copied donation popup (`DonationManager.kt`, `DonationDialogFragment.kt`). It must be stubbed to a no-op, but it isn't needed for content.

**What this means for phase 1:**
- DEX→JAR plus a small "android-shim" JAR (`Context`, `Plugin`, `Log`, `Base64`, `Uri`, no-op dialogs) should cover about **66%** (77/115) of surveyed modules. Adding the WebView resolver brings this to about **85%**.
- UI-heavy settings dialogs are the long tail. They mostly configure the extension and aren't on the search/play path, so stubbing them may leave the core working.
- Long term, push extension authors toward `BasePlugin` (already in `library`) and KMP APIs. The official extensions already show it works.
- Caveat: this is import-level static analysis, not a runtime test. Reflection, `requiresResources`, and what DEX→JAR conversion does to Kotlin metadata still have to be proven by loading real `.cs3` files.

### 2. Video player
`app` uses AndroidX Media3/ExoPlayer in 27 files; it has no desktop equivalent.
- **Recommended: libmpv** (via JNA or a small JNI bridge) rendered into a Compose surface. Handles HLS/DASH, MKV, embedded and external subtitles, hardware decoding on both OSes. GPL build is license-compatible.
- Alternative: VLCJ (libVLC). Mature Java bindings, heavier install.
- Define a `expect`/`actual` player interface in `shared` (play, seek, tracks, subtitles, speed, events) so Android keeps Media3 and desktop uses mpv. Headers/referer per-link (from extractors) must pass through to the player.

### 3. WebView resolver (Cloudflare and JS challenges)
`library/src/jvmMain/.../WebViewResolver.jvm.kt` is a no-op on desktop today. Many providers need it.
- Options: JCEF (embedded Chromium; large, but full fidelity) or driving the system WebView (WKWebView on macOS, WebView2 on Windows) via a small native bridge.
- Recommend JCEF first for one code path on both OSes, revisit size later.

### 4. Everything else in `app`
Android-only pieces to re-home behind `expect`/`actual` or rewrite in Compose: downloads (Android `DownloadManager`/foreground services → coroutine-based downloader with resumable HTTP), local storage (`DataStore`/SharedPreferences → already started in `shared` preference stores), backup/restore, account sync (AniList/MAL/Simkl OAuth → loopback redirect on desktop), notifications, Chromecast (likely drop on desktop initially), picture-in-picture, TV/leanback (not needed).

## Phases

| Phase | Goal | Outcome |
|---|---|---|
| 0. Setup | JDK 21+, build `:desktopApp:run`, read upstream issues/Discord on desktop plans | Running preview; agreement with maintainers on direction |
| 1. Extension loading | Load one real extension on desktop (DEX→JAR bridge), run search + load links | Proves content works end to end |
| 2. Player | mpv-backed player in `shared` with headers, subtitles, track selection | Can watch a stream |
| 3. Core screens | Search, results/details, episodes, player, extensions, settings in Compose | Usable daily-driver |
| 4. WebView + accounts | JCEF resolver, OAuth sync, backups | Parity for most providers |
| 5. Downloads + polish | Downloader, native menus, keyboard shortcuts, auto-update, signing/notarization (Apple Developer ID, Windows code signing) | Shippable `.dmg` and `.msi` |

Phases 1 and 2 are independent and de-risk the whole project; do them before any UI porting.

## Open decisions for you
1. Contribute upstream vs. maintain a fork.
2. Extension strategy: push for JAR builds upstream, or ship the DEX→JAR bridge.
3. JCEF (size ~150 MB) vs. system WebViews.
4. Code signing: needs a paid Apple Developer account for notarized macOS builds.

## Status
- Phase 0 build done (2027-01-01): with Homebrew `openjdk@17` (`JAVA_HOME=/opt/homebrew/opt/openjdk@17`), `./gradlew :desktopApp:run` builds and shows the home screen on macOS. No Android SDK needed for the desktop target.
- Extension survey done (see "Extension survey" above, and the bytecode numbers below).
- Phase 1 done (2027-01-01), on branch `desktop-plugin-loader` (uncommitted). Details below.
- Not yet done: talking to upstream maintainers about desktop plans, and testing on Windows.

## Phase 1 results: extensions on the desktop JVM

**What was built** (branch `desktop-plugin-loader`):
- `desktopApp/.../plugins/DesktopPluginLoader.kt`: unzips a `.cs3`, converts `classes.dex` to a JVM jar with dex2jar 2.4.39 (cached in `~/.cloudstream-desktop/plugin-cache/` by DEX SHA-256 + converter version), loads it with a `URLClassLoader`, calls `load()` or `load(Context)` like Android's `PluginManager`. Refuses `requiresResources` plugins.
- `desktopApp/.../plugins/DesktopRuntime.kt`: startup setup Android does in `CommonActivity` (NewPipe downloader init).
- `desktopApp/.../plugins/PluginSmokeTest.kt` + Gradle task `pluginSmokeTest` (`-Pcs3=a.cs3,b.cs3 -Pquery=... [-PloadOnly]`).
- `androidShim/` (new JVM module): desktop stand-ins for `Context`, `SharedPreferences` (file-backed), `Log`, `Base64`, `Resources`, the app's `Plugin`, `CloudStreamApp` key/value helpers and `DataStore`. Every member was added because converted extension bytecode calls it. 4 unit tests pass (`./gradlew :androidShim:jvmTest`).
- `DownloaderTestImpl` moved from `app` to `library/src/jvmCommonMain` (same package), so desktop and Android share it. **The Android app build with this move is unverified here** (no Android SDK on this Mac).

**Official extensions, full run (load, search, load item, get links):**

| Extension | Result | Notes |
|---|---|---|
| Internet Archive | ✅ 9–10 links | |
| YouTube | ✅ 10 streams + 1 subtitle | Needed NewPipe init on desktop |
| Dailymotion | ❌ 0 links | Library's Dailymotion extractor expects `subtitles.data` as an object; site now sends `[]`. Shared code, so likely broken on Android too (unverified) |
| Twitch | ❌ 0 links | Search works; not diagnosed (probably needs a live channel) |
| Invidious | ❌ no results | Configured public instance returns HTTP 403 to all clients |

**All 79 extensions (5 official + 74 third-party builds), load only** (third-party ones were not pointed at their sites):

| Stage | Load OK |
|---|---|
| DEX→JAR only | 5 official |
| + `Plugin`, `Context`, `Log`, `Base64` shim | 65 / 79 |
| + `dontSanitizeNames` fix (dex2jar renamed Kotlin's `constructor-impl`) | 65 (2 moved to the next blocker) |
| + `SharedPreferences`, `CloudStreamApp`/`DataStore` storage | **70 / 79 (89%)** |

Remaining 9: 5 need a WebView (`android.webkit.ValueCallback`, `CloudflareKiller`, `android.os.Handler`), 3 need Android resources, 1 needs account sync (`SyncRepo`). These belong to phase 4 (WebView + accounts), not to more shims.

**Bytecode scan of 74 third-party builds (via REA):** 68 extend the Android-only `Plugin`. The Android surface they use is small: in the 34 shim-group extensions, all 350 Android call sites (measured with `javap` on the converted jars) are `Log.d/e/w` (299), the `Plugin` constructor (32) and `Base64.decode/encodeToString` (19).

**Limits:** load-only proves extensions link and register; it doesn't prove each third-party scraper works against its site. Windows is untested.
