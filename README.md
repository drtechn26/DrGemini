# DrGemini

**Language:** **English** | [Bahasa Indonesia](README.id.md)  
**Docs:** [Build Guide](docs/BUILD.md) | [Architecture](docs/ARCHITECTURE.md)

A lightweight, high-performance Android WebView client built exclusively for [Google Gemini](https://gemini.google.com/app), engineered to keep long AI prompt generation, DOM updates, and streaming network connections running reliably in the background when switching apps or locking the screen.

![Android](https://img.shields.io/badge/Android-9.0%2B%20(API%2028%2B)-3DDC84?logo=android&logoColor=white)
![Java](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)
![Gradle](https://img.shields.io/badge/Gradle-9.0.0-02303A?logo=gradle&logoColor=white)
![AGP](https://img.shields.io/badge/AGP-8.13.0-0F9D58)
![WebKit](https://img.shields.io/badge/Jetpack%20WebKit-1.18.0-4285F4)
![License](https://img.shields.io/badge/License-MIT-blue)

---

## Why DrGemini?

Running long reasoning or code-generation prompts on Android often breaks when you switch to another app or turn off the screen:

- Native apps and mobile browsers suspend WebView timers (`onPause` / `pauseTimers`), drop GPU/DOM rendering priority, or notify the page via the Page Visibility API (`document.hidden = true`).
- Android 15+ enforces a strict 6-hour limit on `dataSync` foreground services and aggressively restricts background CPU/Wi-Fi sockets.
- Switching back from Recent Apps frequently reloads the page and discards active streaming state.

**DrGemini** solves these issues with a 5-layer persistence architecture wrapped in an ultra-lightweight, zero-shadow flat box UI.

---

## 5-Layer Background Persistence Architecture

```text
User switches app / locks screen
        |
        +--> Layer 1: KeepAliveService (foregroundServiceType="specialUse")
        |              - PARTIAL_WAKE_LOCK (10m lease, renewed every 4m) + WifiLock (LOW_LATENCY on API 29+)
        |              - 4000ms background heartbeat + ConnectivityManager.NetworkCallback monitor
        |
        +--> Layer 2: Chromium Renderer Priority Policy
        |              - setRendererPriorityPolicy(RENDERER_PRIORITY_IMPORTANT, false)
        |              - Automatic recovery via onRenderProcessGone()
        |
        +--> Layer 3: Native Visibility Spoofing (PersistentWebView)
        |              - Overrides 5 visibility callbacks/getters -> View.VISIBLE
        |              - Never calls webView.onPause() or pauseTimers() while active
        |
        +--> Layer 4: Document-Start JS Injection (https://gemini.google.com only)
        |              - Spoofs visibilityState='visible', hidden=false, webkit* props, hasFocus()=true
        |              - Blocks visibilitychange, webkitvisibilitychange, freeze, and pagehide events
        |              - Exclusive Web Lock (navigator.locks) + 100ms rAF timer fallback + __drGeminiNativeTick()
        |
        +--> Layer 5: Process-Level Singleton WebView (PersistentWebViewManager)
                       - MutableContextWrapper decouples WebView from Activity lifecycle
                       - Instant resume from Recents with zero reload or state reset
```

For full technical diagrams, data flows, and implementation details, see [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

---

## Key Features

### Performance & Rendering
- **Async WebView Cold Start:** Pre-warms Chromium off the UI thread in `DrGeminiApp.onCreate()` via `WebViewCompat.startUpWebView()`.
- **Zero-Blank-Frame Splash:** Holds the AndroidX `SplashScreen` only until `onPageCommitVisible()` fires (with a 1.2s safety ceiling).
- **Direct GPU Compositing & Dark Mode:** Hardware-accelerated window with `LAYER_TYPE_NONE`, `setOffscreenPreRaster(true)`, Back-Forward Cache (`BACK_FORWARD_CACHE`), `ALGORITHMIC_DARKENING`, and `largeHeap`.
- **Ultra-Lightweight Flat Box UI:** Square `0dp`-radius, `0dp`-elevation controls rendered in a native bottom-anchored `Dialog` without heavy `CoordinatorLayout` or Material card overdraw.

### Browser Compatibility, Auth & Downloads
- **Dynamic Browser Identity:** Reads the installed System WebView version dynamically, omits the `; wv` token, and synchronizes `Sec-CH-UA` Client Hints via `WebSettingsCompat.setUserAgentMetadata()`.
- **Passkey / WebAuthn & OAuth Popups:** Enables `WEB_AUTHENTICATION_SUPPORT_FOR_APP` and handles `window.open()` OAuth flows inside an in-app popup `Dialog` WebView.
- **Smart Host & `intent://` Routing:** Keeps Google auth and asset hosts (`google.com`, `*.google.com`, regional `google.<tld>`, `accounts.youtube.com`, `googleusercontent.com`, `googleapis.com`, `gstatic.com`) in-app while routing external links (plus `play.google.com` and `maps.google.com`) to Chrome Custom Tabs, with `browser_fallback_url` support for `intent://` links.
- **Authenticated File & ZIP Downloads:** Streams authenticated downloads (such as generated `.zip` archives on `contribution.usercontent.google.com`) directly with WebView `CookieManager` cookies across up to 10 redirects into Android's native **Save As** (`ACTION_CREATE_DOCUMENT`) picker, with `DownloadManager` fallback.
- **Blob & Data URL Support:** Built-in `@JavascriptInterface` bridge (`DrGeminiBridge`) saves `blob:` and `data:` exports directly to `Downloads/DrGemini/`.

### Usability & System Integration
- **Share & Text Selection Target:** Registers `ACTION_SEND` (`text/plain`) and `ACTION_PROCESS_TEXT` (`text/plain`) so you can share or highlight text in any app and send it directly into Gemini's prompt box (and clipboard).
- **Draggable Edge Control Button:** Compact Gemini icon pinned vertically along the right edge (with Android system gesture exclusion and persisted Y ratio) that opens the flat control panel.
- **Live Bilingual UI & Notification:** Instant switching between **English (default)** and **Bahasa Indonesia** (`EN` / `ID`) updates both the control panel and the active foreground notification without reloading the WebView.
- **One-Tap Control Toggles & Actions:** Includes live status bar (`FGS • Lock • Spoof • Mobile/Desktop`), Unrestricted Battery prompt, 4 persistent switches (**Background Keep-Alive**, **Visibility Spoofing**, **Desktop Mode**, **Keep Screen Awake**), **New Chat**, **Reload**, **Copy URL**, **Clear Cache** (preserves login session), **Hide Edge Button**, and **Exit & Stop Background Service**.
- **Full Media, Fullscreen & Back Handling:** Multi-file upload, camera capture via `FileProvider` (with automatic 24-hour temp capture cleanup), WebRTC mic/camera permissions restricted to `*.google.com`, fullscreen video support, edge-to-edge IME resizing (`WindowInsetsCompat`), and Back-to-Background navigation (`moveTaskToBack`).

---

## Tech Stack

| Component | Version / Value |
| :--- | :--- |
| Language | Java 21 |
| Package / Namespace | `com.drtechn.drgemini` |
| Minimum SDK | API 28 (Android 9.0) |
| Target SDK | API 34 (Android 14) |
| Compile SDK | API 36 |
| Android Gradle Plugin | `8.13.0` |
| Gradle Wrapper | `9.0.0` |
| Jetpack WebKit | `androidx.webkit:webkit:1.18.0` |
| AndroidX Browser | `androidx.browser:browser:1.10.0` |
| Core SplashScreen | `androidx.core:core-splashscreen:1.2.0` |
| Core / AppCompat / Material / ConstraintLayout | `1.17.0` / `1.7.1` / `1.13.0` / `2.2.1` |

---

## Project Structure

```text
DrGemini/
|-- .github/
|   `-- workflows/
|       `-- android.yml                               # GitHub Actions CI (debug, release, lint)
|-- app/
|   |-- build.gradle                                  # Module build & dynamic env/properties signing
|   |-- proguard-rules.pro                            # R8 full-mode keep rules for WebKit & JS bridge
|   `-- src/main/
|       |-- AndroidManifest.xml                       # Permissions, FileProvider, Share/ProcessText, specialUse FGS
|       |-- java/com/drtechn/drgemini/
|       |   |-- DrGeminiApp.java                      # Async WebView pre-warming & notification channel init
|       |   |-- MainActivity.java                     # Edge-to-edge host, controls, downloads, WebView clients
|       |   |-- bridge/
|       |   |   `-- DrGeminiBridge.java               # Base64/blob download bridge to Downloads/DrGemini
|       |   |-- config/
|       |   |   |-- LocaleHelper.java                 # Runtime EN/ID localization for Activity & Service
|       |   |   `-- PrefManager.java                  # SharedPreferences persistence (7 preference keys)
|       |   |-- service/
|       |   |   `-- KeepAliveService.java             # specialUse FGS, WakeLock, WifiLock, 4s heartbeat, network callback
|       |   `-- webview/
|       |       |-- PersistentWebView.java            # 5-method visibility-spoofing WebView subclass
|       |       |-- PersistentWebViewManager.java     # Singleton WebView, WebKit features & crash recovery
|       |       |-- SpoofScripts.java                 # Document-start spoof, Web Lock, 100ms rAF watchdog, JS helpers
|       |       `-- UserAgentHelper.java              # Dynamic Chromium UA & Sec-CH-UA metadata builder
|       `-- res/
|           |-- drawable/                             # Flat square UI drawables & Gemini vector icons
|           |-- drawable-v24/                         # Adaptive foreground launcher drawable
|           |-- layout/                               # activity_main.xml & bottom_sheet_controls.xml
|           |-- mipmap-anydpi-v26/                    # Adaptive & monochrome launcher icons
|           |-- mipmap-{mdpi..xxxhdpi}/               # Raster launcher icon densities
|           |-- raw/keep_drgemini.xml                 # R8 resource shrinker keep rules
|           |-- values/                               # Default English strings, light colors & flat themes
|           |-- values-in/                            # Indonesian strings
|           |-- values-night/                         # Dark mode colors & night theme
|           `-- xml/                                  # file_paths.xml (FileProvider), backup & data extraction rules
|-- docs/
|   |-- ARCHITECTURE.md                               # Deep-dive technical architecture & Mermaid diagrams
|   `-- BUILD.md                                      # Cross-platform build, SDK, signing & CI guide
|-- gradle/
|   |-- libs.versions.toml                            # Version catalog (AGP 8.13.0, AndroidX libraries)
|   `-- wrapper/
|       |-- gradle-wrapper.jar
|       `-- gradle-wrapper.properties               # Gradle 9.0.0 wrapper config
|-- .editorconfig                                     # Cross-editor UTF-8 & indentation rules
|-- .gitattributes                                    # Cross-OS LF/CRLF normalization
|-- .gitignore                                        # Excludes build outputs, IDE caches, keystores & local.properties
|-- build.gradle                                      # Root Gradle plugin & clean task config
|-- gradle.properties                                 # Portable JVM & AndroidX flags
|-- gradlew                                           # Unix Gradle wrapper script
|-- gradlew.bat                                       # Windows Gradle wrapper script
|-- keystore.properties.example                       # Template for release signing config
|-- local.properties.example                          # Template for manual Android SDK path
|-- LICENSE                                           # MIT License
|-- README.md                                         # Primary documentation (English)
|-- README.id.md                                      # Indonesian documentation
`-- settings.gradle                                   # Project repositories & :app module include
```

---

## Building from Source (`git clone`)

### Prerequisites
- **JDK 21**
- **Android SDK** with platform **API 36** (and Android SDK Build-Tools)
- Any build environment: **Android Studio**, **IntelliJ IDEA**, **VS Code**, **CLI**, **AndroidIDE**, or **Android Code Studio**

### Quick Start via CLI

```sh
git clone https://github.com/drtechn26/DrGemini.git
cd DrGemini

# On Linux/macOS, ensure gradlew is executable:
chmod +x gradlew

# Build Debug APK
./gradlew assembleDebug

# Build R8-minified Release APK
# (Falls back to debug signing automatically if keystore.properties / env vars are not set)
./gradlew assembleRelease
```

On Windows Command Prompt / PowerShell, use `gradlew.bat` instead of `./gradlew`.  
Output APKs are generated under `app/build/outputs/apk/debug/` and `app/build/outputs/apk/release/`.

### Release Signing & Environment Setup
- To sign release builds with your own key, copy `keystore.properties.example` to `keystore.properties` (or set `DRGEMINI_KEYSTORE_FILE`, `DRGEMINI_KEYSTORE_PASSWORD`, `DRGEMINI_KEY_ALIAS`, `DRGEMINI_KEY_PASSWORD`).
- If `keystore.properties` is missing after a fresh `git clone`, `assembleRelease` logs a notice and falls back to `signingConfigs.debug` so local testing works out of the box. **Do not distribute debug-signed release APKs publicly.**
- For detailed setup on Windows/macOS/Linux, Android Studio, AndroidIDE, Android Code Studio, and `keytool` generation, see [docs/BUILD.md](docs/BUILD.md).

---

## Recommended First-Run Setup

1. **Allow Notifications:** Required on Android 13+ so `KeepAliveService` can display its ongoing low-priority status notification and quick controls (**Show Menu** / **Stop**).
2. **Allow Unrestricted Battery:** DrGemini automatically prompts to exclude itself from battery optimization on first launch. On aggressive OEM ROMs (Xiaomi/HyperOS, Samsung One UI, Oppo/Realme ColorOS, Vivo FunTouch), verify **Settings -> Apps -> DrGemini -> Battery -> Unrestricted** so the OS does not freeze background network sockets.
3. **Clean Exit:** Pressing Back moves DrGemini to the background to preserve active chats. To shut down completely and release all wake/Wi-Fi locks, tap **Stop** in the notification shade or **Exit & Stop Background Service** in the control panel.

---

## Permissions Explained

| Permission | Purpose |
| :--- | :--- |
| `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` | Load `gemini.google.com`, monitor connectivity changes, and manage Wi-Fi lock |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE` | Keep background WebView rendering and streaming alive without the Android 15+ 6-hour `dataSync` timeout |
| `POST_NOTIFICATIONS` | Show ongoing low-priority background status notification and quick actions (Android 13+) |
| `WAKE_LOCK` | Hold `PARTIAL_WAKE_LOCK` and `WifiLock` during background prompt execution |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Prompt user to grant Unrestricted battery mode to prevent Doze socket throttling |
| `RECORD_AUDIO`, `MODIFY_AUDIO_SETTINGS`, `CAMERA` | Optional runtime permissions for Gemini Voice/Live and direct camera attachment uploads (restricted to `*.google.com`) |
| `WRITE_EXTERNAL_STORAGE` (`maxSdkVersion="28"`) | Legacy download fallback on Android 9 only |

---

## Technical Notes & Disclaimer

- **Google Account Sign-In:** Android System WebView still transmits the `X-Requested-With` header. If a specific device or account configuration triggers a WebView OAuth check during sign-in, toggle **Desktop Mode** from the edge control panel and retry.
- **Battery Impact:** Holding a `PARTIAL_WAKE_LOCK` and `WifiLock` intentionally prioritizes uninterrupted background streaming over standby battery savings. Use **Exit & Stop Background Service** (or **Stop** in the notification) when background execution is no longer needed.
- **Disclaimer:** DrGemini is an independent, unofficial open-source wrapper for the Gemini web application and is not affiliated with, endorsed by, or sponsored by Google LLC. Google and Gemini are trademarks of Google LLC.

---

## Contributing & License

Contributions, bug reports, and device-specific OEM compatibility improvements are welcome via Pull Requests and Issues.

Licensed under the **MIT License**. See [LICENSE](LICENSE) for details.
