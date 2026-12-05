# Building DrGemini from Source

This guide covers cloning, configuring, signing, and building **DrGemini** across desktop and mobile environments.

---

## 1. Requirements

| Requirement | Version / Details |
| :--- | :--- |
| **JDK** | Java 21 (Temurin, Oracle, or OpenJDK 21) |
| **Android SDK** | Compile SDK **API 36** (`platforms;android-36`) + Build-Tools |
| **Gradle** | Wrapper **9.0.0** (included via `gradlew` / `gradlew.bat`) |
| **Android Gradle Plugin** | `8.13.0` (configured in `gradle/libs.versions.toml`) |
| **Network Access** | Required on first build to fetch Gradle 9.0.0 and Maven/Google dependencies |

---

## 2. Clone the Repository

```sh
git clone https://github.com/drtechn26/DrGemini.git
cd DrGemini
```

On Linux or macOS, verify that `gradlew` has execute permissions:

```sh
chmod +x gradlew
```

---

## 3. Configure the Android SDK Path

- **Android Studio / IntelliJ IDEA:** Automatically generates `local.properties` when opening the project.
- **CLI / VS Code / CI:** Either export `ANDROID_HOME` (or `ANDROID_SDK_ROOT`) in your environment, or copy `local.properties.example` to `local.properties` and set `sdk.dir`:

```sh
cp local.properties.example local.properties
# Edit local.properties and uncomment the sdk.dir line for your OS
```

> [!NOTE]
> `local.properties` is ignored by `.gitignore` and must never be committed.

---

## 4. Building by Environment

### Option A: Command Line (Linux / macOS / Windows)

```sh
# Linux / macOS
./gradlew assembleDebug
./gradlew assembleRelease
./gradlew lintDebug

# Windows (CMD / PowerShell)
gradlew.bat assembleDebug
gradlew.bat assembleRelease
gradlew.bat lintDebug
```

Generated APKs are placed in:
- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release.apk`

### Option B: Android Studio (PC)
1. Select **File -> Open** and choose the cloned `DrGemini/` root folder.
2. Wait for Gradle Sync (ensure **Gradle JDK** in **Settings -> Build, Execution, Deployment -> Build Tools -> Gradle** is set to **JDK 21**).
3. Use **Build -> Build Bundle(s) / APK(s) -> Build APK(s)** or run directly on an emulator/device (`minSdk 28` / Android 9.0+).

### Option C: AndroidIDE / Android Code Studio (On-Device)
1. Ensure the IDE is configured with **Java 21** and Android SDK platform **API 36**.
2. Open the `DrGemini/` folder directly (each IDE maintains its own local cache/workspace metadata ignored by `.gitignore`).
3. Run Debug or Release build from the IDE toolbar or terminal.

---

## 5. Release Keystore & Signing Setup

`app/build.gradle` resolves signing credentials in the following priority order:

1. **Environment variables** (recommended for CI/CD):
   - `DRGEMINI_KEYSTORE_FILE`
   - `DRGEMINI_KEYSTORE_PASSWORD`
   - `DRGEMINI_KEY_ALIAS`
   - `DRGEMINI_KEY_PASSWORD`
2. **`keystore.properties`** in the project root (ignored by `.gitignore`).
3. **Automatic debug-signing fallback:** If neither is configured (e.g., immediately after `git clone`), `assembleRelease` logs a notice and uses `signingConfigs.debug` so local R8 release verification succeeds without manual setup.

> [!WARNING]
> Never distribute a debug-signed release APK or upload it to an app store. Always configure a real release keystore before publishing.

### Creating a New Release Keystore

```sh
mkdir -p ../keystores
keytool -genkeypair -v \
  -keystore ../keystores/drgemini-release.jks \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -alias drgemini
```

Then copy `keystore.properties.example` to `keystore.properties` and update it:

```sh
cp keystore.properties.example keystore.properties
```

```properties
storeFile=../keystores/drgemini-release.jks
storePassword=YOUR_STORE_PASSWORD
keyAlias=drgemini
keyPassword=YOUR_KEY_PASSWORD
```

> [!TIP]
> `storeFile` supports absolute paths as well as paths relative to either the root project directory or `app/`. Storing the `.jks` file outside the repository folder prevents accidental deletion or commits.

---

## 6. Continuous Integration (GitHub Actions)

The workflow at `.github/workflows/android.yml` builds every push and pull request on `ubuntu-latest` using JDK 21, the runner's Android SDK (`sdkmanager --licenses`), and `gradle/actions/setup-gradle`, running:

```sh
./gradlew assembleDebug assembleRelease lintDebug --stacktrace
```

To sign release builds inside GitHub Actions using your own key, add repository secrets (`DRGEMINI_KEYSTORE_BASE64`, `DRGEMINI_KEYSTORE_PASSWORD`, `DRGEMINI_KEY_ALIAS`, `DRGEMINI_KEY_PASSWORD`), decode the keystore into a temporary file, and pass `DRGEMINI_KEYSTORE_FILE` as an environment variable.

---

## 7. Troubleshooting

| Issue | Fix |
| :--- | :--- |
| `./gradlew: Permission denied` on Linux/macOS | Run `chmod +x gradlew` (or `bash gradlew assembleDebug`). |
| Unsupported class file major version / Java version error | Verify `java -version` and your IDE's Gradle JDK are both **JDK 21**. |
| `SDK location not found` | Set `ANDROID_HOME` or create `local.properties` from `local.properties.example`. |
| Windows line-ending errors in shell scripts | Ensure Git did not check out `gradlew` with CRLF; `.gitattributes` enforces LF automatically (`git checkout -- gradlew`). |
| R8 release build crashes at runtime on WebKit/JS reflection | Keep the rules in `app/proguard-rules.pro` and `app/src/main/res/raw/keep_drgemini.xml` intact. |
