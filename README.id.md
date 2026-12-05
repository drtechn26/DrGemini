# DrGemini

**Bahasa:** [English](README.md) | **Bahasa Indonesia**  
**Dokumentasi:** [Panduan Build](docs/BUILD.md) | [Arsitektur Teknis](docs/ARCHITECTURE.md)

Klien Android WebView yang ringan dan berkinerja tinggi khusus untuk [Google Gemini](https://gemini.google.com/app), dirancang agar proses generasi prompt panjang, pembaruan DOM, dan koneksi streaming tetap berjalan andal di latar belakang saat Anda berpindah aplikasi atau mengunci layar.

![Android](https://img.shields.io/badge/Android-9.0%2B%20(API%2028%2B)-3DDC84?logo=android&logoColor=white)
![Java](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)
![Gradle](https://img.shields.io/badge/Gradle-9.0.0-02303A?logo=gradle&logoColor=white)
![AGP](https://img.shields.io/badge/AGP-8.13.0-0F9D58)
![WebKit](https://img.shields.io/badge/Jetpack%20WebKit-1.18.0-4285F4)
![License](https://img.shields.io/badge/License-MIT-blue)

---

## Mengapa DrGemini?

Menjalankan prompt penalaran panjang atau generasi kode di Android sering terputus saat berpindah aplikasi atau layar mati:

- Aplikasi biasa dan browser mobile menjeda timer WebView (`onPause` / `pauseTimers`), menurunkan prioritas rendering GPU/DOM, atau memberi tahu halaman lewat Page Visibility API (`document.hidden = true`).
- Android 15+ membatasi foreground service tipe `dataSync` maksimal 6 jam dan membatasi soket CPU/Wi-Fi di latar belakang.
- Kembali dari Recent Apps sering memuat ulang halaman dan menghapus progres streaming yang sedang berjalan.

**DrGemini** mengatasi masalah tersebut dengan arsitektur persistensi 5 lapis dalam antarmuka kotak datar (*flat box*) tanpa bayangan yang sangat ringan.

---

## Arsitektur Persistensi Latar Belakang 5 Lapis

```text
Pengguna berpindah aplikasi / mengunci layar
        |
        +--> Lapis 1: KeepAliveService (foregroundServiceType="specialUse")
        |              - PARTIAL_WAKE_LOCK (lease 10 menit, diperbarui tiap 4 menit) + WifiLock (LOW_LATENCY di API 29+)
        |              - Heartbeat latar belakang tiap 4000ms + monitor ConnectivityManager.NetworkCallback
        |
        +--> Lapis 2: Kebijakan Prioritas Renderer Chromium
        |              - setRendererPriorityPolicy(RENDERER_PRIORITY_IMPORTANT, false)
        |              - Pemulihan otomatis saat crash lewat onRenderProcessGone()
        |
        +--> Lapis 3: Native Visibility Spoofing (PersistentWebView)
        |              - Meng-override 5 callback/getter visibilitas -> selalu View.VISIBLE
        |              - Tidak memanggil webView.onPause() atau pauseTimers() saat aktif
        |
        +--> Lapis 4: Injeksi JS Document-Start (khusus https://gemini.google.com)
        |              - Memalsukan visibilityState='visible', hidden=false, properti webkit*, hasFocus()=true
        |              - Memblokir event visibilitychange, webkitvisibilitychange, freeze, dan pagehide
        |              - Web Lock eksklusif (navigator.locks) + fallback rAF 100ms + __drGeminiNativeTick()
        |
        +--> Lapis 5: Singleton WebView Level Proses (PersistentWebViewManager)
                       - MutableContextWrapper memisahkan WebView dari siklus hidup Activity
                       - Lanjut instan dari Recent Apps tanpa reload atau reset sesi
```

Untuk diagram lengkap, alur download, dan detail teknis tiap modul, lihat [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

---

## Fitur Utama

### Performa & Rendering
- **Async WebView Cold Start:** Memanaskan mesin Chromium di luar UI thread pada `DrGeminiApp.onCreate()` via `WebViewCompat.startUpWebView()`.
- **Zero-Blank-Frame Splash:** Menahan AndroidX `SplashScreen` hanya sampai `onPageCommitVisible()` terpanggil (batas aman maksimal 1,2 detik).
- **Kompositing GPU Langsung & Mode Gelap:** Akselerasi hardware penuh (`LAYER_TYPE_NONE`), `setOffscreenPreRaster(true)`, `BACK_FORWARD_CACHE`, `ALGORITHMIC_DARKENING`, dan `largeHeap`.
- **UI Flat Box Ultra-Ringan:** Panel kontrol kotak radius `0dp` tanpa bayangan di `Dialog` bawah native tanpa `CoordinatorLayout` maupun overdraw kartu Material.

### Kompatibilitas Browser, Autentikasi & Unduhan
- **Identitas Browser Dinamis:** Membaca versi System WebView terpasang secara dinamis, menghapus penanda `; wv`, dan menyinkronkan Client Hints `Sec-CH-UA` via `WebSettingsCompat.setUserAgentMetadata()`.
- **Passkey / WebAuthn & Popup OAuth:** Mengaktifkan `WEB_AUTHENTICATION_SUPPORT_FOR_APP` dan menangani `window.open()` login/OAuth di `Dialog` WebView dalam aplikasi.
- **Routing Host Cerdas & `intent://`:** Menjaga domain Google (`google.com`, `*.google.com`, `google.<tld>`, `accounts.youtube.com`, `googleusercontent.com`, `googleapis.com`, `gstatic.com`) tetap di dalam aplikasi sementara tautan eksternal (termasuk `play.google.com` & `maps.google.com`) dibuka lewat Chrome Custom Tabs, lengkap dengan penanganan `browser_fallback_url` pada URI `intent://`.
- **Unduhan File & ZIP Terautentikasi:** Mengunduh file berautentikasi (mis. arsip `.zip` di `contribution.usercontent.google.com`) langsung dengan cookie `CookieManager` hingga 10 kali redirect lalu menyimpannya lewat dialog **Simpan Sebagai** (`ACTION_CREATE_DOCUMENT`), dengan fallback ke `DownloadManager`.
- **Dukungan URL `blob:` & `data:`:** Bridge `@JavascriptInterface` (`DrGeminiBridge`) menyimpan ekspor `blob:` dan `data:` langsung ke folder `Downloads/DrGemini/`.

### Kemudahan Penggunaan & Integrasi Sistem
- **Target Share & Seleksi Teks:** Mendaftarkan `ACTION_SEND` (`text/plain`) dan `ACTION_PROCESS_TEXT` (`text/plain`) agar teks yang dibagikan atau diblok dari aplikasi lain otomatis disalin ke clipboard dan disisipkan ke kolom prompt Gemini.
- **Tombol Tepi Dapat Digeser:** Tombol ikon Gemini di sisi kanan layar (dengan exclusion area gestur sistem Android dan penyimpanan posisi vertikal `pill_y_ratio`).
- **UI & Notifikasi Dwibahasa Langsung:** Pergantian bahasa **English (default)** dan **Bahasa Indonesia** (`EN` / `ID`) memperbarui teks panel kontrol dan notifikasi layanan secara langsung tanpa memuat ulang WebView.
- **Panel Kontrol Lengkap:** Menampilkan ringkasan status (`FGS • Lock • Spoof • Mobile/Desktop`), tombol pintas **Bebaskan dari Optimasi Baterai**, 4 sakelar (**Keep-Alive Latar Belakang**, **Spoofing Visibilitas**, **Mode Desktop**, **Tahan Layar Menyala**), **Chat Baru**, **Muat Ulang**, **Salin URL**, **Hapus Cache** (sesi login tetap terjaga), **Sembunyikan Tombol Tepi**, dan **Keluar & Matikan Service Latar Belakang**.
- **Media Penuh, Layar Penuh & Navigasi Kembali:** Unggah multi-file, pengambilan foto kamera via `FileProvider` (pembersihan otomatis foto sementara >24 jam), izin mikrofon/kamera WebRTC khusus `*.google.com`, pemutar video fullscreen, penyesuaian keyboard IME (`WindowInsetsCompat`), serta tombol Back yang memindahkan aplikasi ke latar belakang (`moveTaskToBack`).

---

## Stack Teknologi

| Komponen | Versi / Nilai |
| :--- | :--- |
| Bahasa | Java 21 |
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

## Struktur Proyek

```text
DrGemini/
|-- .github/
|   `-- workflows/
|       `-- android.yml                               # CI GitHub Actions (debug, release, lint)
|-- app/
|   |-- build.gradle                                  # Konfigurasi build modul & signing dinamis env/properties
|   |-- proguard-rules.pro                            # Aturan keep R8 full-mode untuk WebKit & bridge JS
|   `-- src/main/
|       |-- AndroidManifest.xml                       # Izin, FileProvider, Share/ProcessText, specialUse FGS
|       |-- java/com/drtechn/drgemini/
|       |   |-- DrGeminiApp.java                      # Pre-warming WebView asinkron & kanal notifikasi
|       |   |-- MainActivity.java                     # Host edge-to-edge, panel kontrol, download, klien WebView
|       |   |-- bridge/
|       |   |   `-- DrGeminiBridge.java               # Bridge unduhan Base64/blob ke Downloads/DrGemini
|       |   |-- config/
|       |   |   |-- LocaleHelper.java                 # Lokalisasi runtime EN/ID untuk Activity & Service
|       |   |   `-- PrefManager.java                  # Persistensi SharedPreferences (7 kunci preferensi)
|       |   |-- service/
|       |   |   `-- KeepAliveService.java             # FGS specialUse, WakeLock, WifiLock, heartbeat 4 detik
|       |   `-- webview/
|       |       |-- PersistentWebView.java            # Subclass WebView dengan 5 override visibilitas
|       |       |-- PersistentWebViewManager.java     # Singleton WebView, fitur WebKit & pemulihan crash
|       |       |-- SpoofScripts.java                 # Spoof document-start, Web Lock, watchdog rAF 100ms
|       |       `-- UserAgentHelper.java              # Builder dinamis Chromium UA & metadata Sec-CH-UA
|       `-- res/
|           |-- drawable/                             # Drawable UI flat & ikon vektor Gemini
|           |-- drawable-v24/                         # Drawable foreground ikon adaptif
|           |-- layout/                               # activity_main.xml & bottom_sheet_controls.xml
|           |-- mipmap-anydpi-v26/                    # Ikon launcher adaptif & monokrom
|           |-- mipmap-{mdpi..xxxhdpi}/               # Aset ikon raster berbagai kepadatan
|           |-- raw/keep_drgemini.xml                 # Aturan keep resource R8
|           |-- values/                               # String default Inggris, warna terang & tema
|           |-- values-in/                            # String Bahasa Indonesia
|           |-- values-night/                         # Warna & tema mode gelap
|           `-- xml/                                  # file_paths.xml (FileProvider), aturan backup & ekstraksi
|-- docs/
|   |-- ARCHITECTURE.md                               # Dokumentasi teknis arsitektur & diagram Mermaid
|   `-- BUILD.md                                      # Panduan lengkap build lintas platform, SDK, signing & CI
|-- gradle/
|   |-- libs.versions.toml                            # Katalog versi library & plugin
|   `-- wrapper/
|       |-- gradle-wrapper.jar
|       `-- gradle-wrapper.properties               # Konfigurasi wrapper Gradle 9.0.0
|-- .editorconfig                                     # Aturan encoding UTF-8 & indentasi lintas editor
|-- .gitattributes                                    # Normalisasi line ending LF/CRLF lintas OS
|-- .gitignore                                        # Mengecualikan output build, cache IDE, keystore & local.properties
|-- build.gradle                                      # Konfigurasi plugin root & task clean
|-- gradle.properties                                 # Pengaturan JVM & AndroidX portabel
|-- gradlew                                           # Script Gradle wrapper Unix
|-- gradlew.bat                                       # Script Gradle wrapper Windows
|-- keystore.properties.example                       # Contoh konfigurasi release signing
|-- local.properties.example                          # Contoh path Android SDK lokal
|-- LICENSE                                           # Lisensi MIT
|-- README.md                                         # Dokumentasi utama (Bahasa Inggris)
|-- README.id.md                                      # Dokumentasi Bahasa Indonesia
`-- settings.gradle                                   # Repositori proyek & modul :app
```

---

## Build dari Source (`git clone`)

### Prasyarat
- **JDK 21**
- **Android SDK** dengan platform **API 36** (dan Android SDK Build-Tools)
- IDE atau CLI pilihan: **Android Studio**, **IntelliJ IDEA**, **VS Code**, **Terminal/CLI**, **AndroidIDE**, atau **Android Code Studio**

### Mulai Cepat via CLI

```sh
git clone https://github.com/drtechn26/DrGemini.git
cd DrGemini

# Di Linux/macOS, pastikan gradlew executable:
chmod +x gradlew

# Build Debug APK
./gradlew assembleDebug

# Build Release APK (R8 aktif)
# (Otomatis fallback ke debug signing bila keystore.properties / env var belum diatur)
./gradlew assembleRelease
```

Di Windows Command Prompt / PowerShell, gunakan `gradlew.bat`.  
Hasil APK tersimpan di `app/build/outputs/apk/debug/` dan `app/build/outputs/apk/release/`.

### Konfigurasi Keystore Release
- Untuk menandatangani APK release dengan kunci produksi Anda sendiri, salin `keystore.properties.example` menjadi `keystore.properties` (atau setel variabel lingkungan `DRGEMINI_KEYSTORE_FILE`, `DRGEMINI_KEYSTORE_PASSWORD`, `DRGEMINI_KEY_ALIAS`, `DRGEMINI_KEY_PASSWORD`).
- Bila `keystore.properties` belum tersedia setelah `git clone`, `assembleRelease` akan otomatis memakai `signingConfigs.debug` agar hasil build bisa langsung diuji coba. **Jangan mendistribusikan APK release yang ditandatangani debug key ke publik.**
- Panduan lengkap untuk PC (Windows/macOS/Linux), Android Studio, AndroidIDE, Android Code Studio, serta pembuatan keystore dengan `keytool` tersedia di [docs/BUILD.md](docs/BUILD.md).

---

## Pengaturan Awal yang Disarankan

1. **Izinkan Notifikasi:** Diperlukan pada Android 13+ agar `KeepAliveService` dapat menampilkan notifikasi status latar belakang serta tombol cepat (**Tampilkan Tombol** / **Matikan**).
2. **Bebaskan Optimasi Baterai:** DrGemini otomatis meminta pengecualian optimasi baterai saat pertama kali dibuka. Pada ROM OEM agresif (Xiaomi/HyperOS, Samsung One UI, Oppo/Realme ColorOS, Vivo FunTouch), pastikan **Pengaturan -> Aplikasi -> DrGemini -> Baterai -> Tanpa Batasan**.
3. **Keluar Secara Bersih:** Menekan tombol Back akan memindahkan DrGemini ke latar belakang agar sesi chat tetap aktif. Untuk menutup total dan melepaskan WakeLock/WifiLock, tekan **Matikan** pada notifikasi atau **Keluar & Matikan Service Latar Belakang** di panel kontrol.

---

## Lisensi & Catatan

- **Login Akun Google:** Jika perangkat atau akun tertentu memicu pemeriksaan OAuth WebView, aktifkan **Mode Desktop** dari panel kontrol lalu coba lagi.
- **Penafian:** DrGemini adalah proyek open-source independen tidak resmi untuk aplikasi web Gemini dan tidak berafiliasi dengan atau disponsori oleh Google LLC.

Dilisensikan di bawah **MIT License**. Lihat [LICENSE](LICENSE) untuk detail selengkapnya.
