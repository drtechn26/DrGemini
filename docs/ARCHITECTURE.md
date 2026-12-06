# DrGemini Technical Architecture

This document describes the internal architecture, background persistence pipeline, WebView lifecycle, JS bridge contract, and preference storage implemented in `com.drtechn.drgemini`.

---

## 1. High-Level Component Map

```mermaid
flowchart TD
    App["DrGeminiApp\n(Application)"] -->|creates channel| Service["KeepAliveService\n(Foreground Service: specialUse)"]
    App -->|startUpWebView| Manager["PersistentWebViewManager\n(Process Singleton)"]

    Activity["MainActivity\n(Edge-to-Edge Host)"] -->|attachOrCreate / detach| Manager
    Manager -->|wraps MutableContextWrapper| WebView["PersistentWebView\n(WebView Subclass)"]
    Manager -->|injects DOCUMENT_START_SCRIPT| Spoof["SpoofScripts\n(JS Spoof + Web Lock + rAF)"]
    Manager -->|scopes WebMessageListener / token bridge| Bridge["DrGeminiBridge\n(Chunked MediaStore Exporter)"]
    Manager -->|sets UA + Sec-CH-UA| UA["UserAgentHelper"]

    Service -->|4000ms heartbeat| WebView
    Service -->|WakeLock 10m/4m + WifiLock| OS["Android Power & Wi-Fi"]
    Service -->|NetworkCallback| WebView

    Activity <-->|prefs| Prefs["PrefManager\n(SharedPreferences)"]
    Activity -->|wrap context| Locale["LocaleHelper\n(EN / ID)"]
    Service -->|wrap context| Locale
```

---

## 2. Background Persistence Pipeline (5 Layers)

### Layer 1 — `KeepAliveService` (`service/KeepAliveService.java`)
- **Service type:** `foregroundServiceType="specialUse"` (`ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE` on Android 14+/API 34+), `android:stopWithTask="false"`. This avoids Android 15+'s 6-hour `dataSync` foreground service timeout.
- **CPU & Wi-Fi locks:**
  - `PowerManager.PARTIAL_WAKE_LOCK` (`DrGemini:BackgroundStreamLock`) acquired with a 10-minute lease (`WAKELOCK_LEASE_MS`) and renewed every 4 minutes (`WAKELOCK_RENEW_MS`).
  - `WifiManager.WifiLock` using `WIFI_MODE_FULL_LOW_LATENCY` on Android 10+ (API 29+) and `WIFI_MODE_FULL_HIGH_PERF` on Android 9 (API 28).
- **Network monitoring:** Registers a `ConnectivityManager.NetworkCallback` (`NET_CAPABILITY_INTERNET`) that updates the ongoing notification text (`Online` / `Offline`) and triggers `pulseBackgroundHeartbeat()` immediately when connectivity returns.
- **Heartbeat loop:** When the app leaves the foreground (`sAppInForeground == false`), a `Handler` ticks every `4000ms` (`HEARTBEAT_INTERVAL_MS`), renews locks if needed, and invokes `wv.pulseBackgroundHeartbeat()`.
- **Notification controls:** Channel `drgemini_keep_alive_channel` (`IMPORTANCE_LOW`, silent, no badge), notification ID `20261`, offering two `PendingIntent` actions: **Show Menu** (`EXTRA_SHOW_PILL = true`) and **Stop** (`ACTION_EXIT_ALL`, which broadcasts `BROADCAST_EXIT_APP` and permanently destroys the WebView).

### Layer 2 — Chromium Renderer Priority (`PersistentWebViewManager` & `PersistentWebView`)
- Calls `setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)` so Android treats the WebView renderer process as foreground-critical.
- Handles `WebViewClient.onRenderProcessGone()` inside `MainActivity` (`GeminiWebViewClient`) by invoking `PersistentWebViewManager.recreateAfterRendererCrash()` and reloading the last active HTTPS URL.

### Layer 3 — Native Visibility Spoofing (`webview/PersistentWebView.java`)
When `spoofVisibleInBackground` is enabled (default `true`) and the view is not tearing down, `PersistentWebView` intercepts visibility propagation at the Android View layer:
- `dispatchWindowVisibilityChanged(int)` -> forces `View.VISIBLE`
- `onWindowVisibilityChanged(int)` -> forces `View.VISIBLE`
- `onVisibilityChanged(View, int)` -> forces `View.VISIBLE`
- `onVisibilityAggregated(boolean)` -> forces `true`
- `getWindowVisibility()` -> returns `View.VISIBLE` when attached to window

Additionally, `MainActivity.onPause()` and `MainActivity.onStop()` intentionally call `webView.ensureActiveForBackground()` (`onResume()` + `resumeTimers()` + `RENDERER_PRIORITY_IMPORTANT`) instead of pausing WebView timers.

### Layer 4 — Document-Start JS Injection (`webview/SpoofScripts.java`)
Registered via `WebViewCompat.addDocumentStartJavaScript()` strictly for origin `https://gemini.google.com` (with idempotent re-injection in `onPageStarted()` and `onPageFinished()` as a safety net):
- **Visibility & focus getters:** Redefines `Document.prototype.visibilityState` (`'visible'`), `hidden` (`false`), `webkitVisibilityState`, `webkitHidden`, and `hasFocus()` (`true`).
- **Event suppression:** Registers capturing listeners on `window` and `document` for `visibilitychange`, `webkitvisibilitychange`, `freeze`, and `pagehide` that call `ev.stopImmediatePropagation()` while spoofing is enabled.
- **Exclusive Web Lock:** Calls `navigator.locks.request('drgemini_keepalive_lock', { mode: 'exclusive' }, ...)` to discourage Chromium background tab freezing.
- **100ms `requestAnimationFrame` Fallback:** Wraps `requestAnimationFrame` / `cancelAnimationFrame` so every scheduled frame races native VSync against a `100ms` `setTimeout`, and exposes `window.__drGeminiNativeTick()` for `KeepAliveService` to flush pending callbacks every 4 seconds.

### Layer 5 — Singleton WebView Detach/Reattach (`webview/PersistentWebViewManager.java`)
- Instantiates `PersistentWebView` with a `MutableContextWrapper`.
- On `MainActivity.onDestroy()` (when not `exitingCleanly`, e.g., configuration change or system activity eviction), `detachForActivityDestroy()` swaps in a safe `detachedClient`, removes the `WebView` from its parent container, and resets the base context to `ApplicationContext` without destroying the WebView or dropping active Gemini streams.
- On next `MainActivity.onCreate()`, `attachOrCreate()` rebinds the live `Activity` context and reattaches the existing WebView instantly.

---

## 3. Browser Identity, Navigation & Popups

### `UserAgentHelper.java`
1. Detects the installed Chromium WebView version via `WebViewCompat.getCurrentWebViewPackage()`, falling back to parsing `WebSettings.getDefaultUserAgent()`, and finally `"145.0.0.0"`.
2. Builds a clean User-Agent string without the `; wv` WebView flag:
   - **Mobile:** `Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/<major>.0.0.0 Mobile Safari/537.36`
   - **Desktop:** `Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/<major>.0.0.0 Safari/537.36`
3. Synchronizes Client Hints (`Sec-CH-UA`, platform, architecture, bitness, mobile flag) via `WebSettingsCompat.setUserAgentMetadata()` when `WebViewFeature.USER_AGENT_METADATA` is supported.

### Host Routing & Popups (`MainActivity.java`)
- `isInAppHost()` allows `google.com`, `*.google.com`, regional `google.<tld>`, `accounts.youtube.com`, `googleusercontent.com`, `googleapis.com`, and `gstatic.com` to stay inside the WebView, while explicitly routing `play.google.com`, `maps.google.com`, and all non-Google URLs to Chrome Custom Tabs (`CustomTabsIntent`) or `ACTION_VIEW`.
- `intent://` links resolve `browser_fallback_url` or fallback `ACTION_VIEW` safely.
- `onCreateWindow()` renders Google OAuth/account popups inside an in-app `Dialog` hosting a dedicated popup `WebView` sharing `CookieManager` cookies, and intercepts external popup targets to Custom Tabs.

---

## 4. Download & File Handling Pipeline

```mermaid
flowchart LR
    DL["WebView DownloadListener"] -->|blob: URL| Blob["SpoofScripts.buildBlobDownloadJs()\n384 KiB Blob.slice -> chunked stream"]
    DL -->|data: URL| Data["PersistentWebViewManager\n.saveDataUrlDirectly()"]
    Blob --> Bridge["DrGeminiBridge (Token + Origin Scoped)"]
    Data --> Bridge
    Bridge -->|API 29+| MediaStore["MediaStore.Downloads\nDownloads/DrGemini/"]
    Bridge -->|API 28| LegacyDir["Public Downloads/DrGemini/"]

    DL -->|http/https URL| Picker["ACTION_CREATE_DOCUMENT\nSave As Picker"]
    Picker -->|Uri chosen| Http["HttpURLConnection\nCookieManager + up to 10 redirects"]
    Picker -->|Unavailable| DM["DownloadManager Fallback"]
```

- **Camera & File Upload (`onShowFileChooser`):** Supports multi-file selection (`EXTRA_ALLOW_MULTIPLE`) and camera capture (`MediaStore.ACTION_IMAGE_CAPTURE`) backed by `FileProvider` (`${applicationId}.fileprovider`, mapped to `cache/captures/`). Capture files older than 24 hours (`CAPTURE_RETENTION_MS`) are pruned automatically.
- **Share & Process Text:** Incoming `ACTION_SEND` and `ACTION_PROCESS_TEXT` (`text/plain`) intents copy the shared text to clipboard and inject it into Gemini's prompt field via `SpoofScripts.buildInsertTextJs()`.

---

## 5. Configuration, Localization & ProGuard

- **`PrefManager.java` (`drgemini_prefs`):**
  - `keep_alive_enabled` (default `true`)
  - `spoof_visibility_enabled` (default `true`)
  - `desktop_mode_enabled` (default `false`)
  - `keep_screen_on` (default `false`)
  - `show_edge_pill` (default `true`)
  - `pill_y_ratio` (default `0.45f`, clamped `[0.12f, 0.85f]`)
  - `app_language` (default `"en"`, supports `"en"` / `"id"`)
- **`LocaleHelper.java`:** Wraps `Context` configuration with `Locale.ENGLISH` or `id-ID` (`in-ID`) at runtime without recreating the `Activity` or reloading the `WebView`.
- **`proguard-rules.pro` & `res/raw/keep_drgemini.xml`:** Preserves `@JavascriptInterface`, `DrGeminiBridge`, `androidx.webkit.**`, `org.chromium.support_lib_boundary.**`, `ViewBinding` classes, and UI drawable/icon resources under AGP 8.13.0 R8 Full Mode.
