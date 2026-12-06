# ==============================================================================
# DrGemini R8 / ProGuard Rules (AGP 8.13.0 - R8 Full Mode)
# ==============================================================================

# Pertahankan atribut refleksi, tipe generik, anotasi runtime, dan stack trace
-keepattributes JavascriptInterface, *Annotation*, Signature, InnerClasses, EnclosingMethod, RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations, AnnotationDefault, SourceFile, LineNumberTable

# Pertahankan kelas anotasi @JavascriptInterface (wajib di R8 full mode) & jembatan JS
-keep class android.webkit.JavascriptInterface { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.drtechn.drgemini.bridge.** { *; }

# Pertahankan AndroidX WebKit 1.18.0 & Chromium Support Library Boundary Interfaces
# Mencegah kegagalan refleksi Proxy/InvocationHandler pada addDocumentStartJavaScript,
# startUpWebView, setUserAgentMetadata, dan WebSettingsCompat di build Release.
-keep class org.chromium.support_lib_boundary.** { *; }
-keep interface org.chromium.support_lib_boundary.** { *; }
-keep class androidx.webkit.** { *; }
-keep interface androidx.webkit.** { *; }
-keep class * implements androidx.webkit.WebViewOutcomeReceiver { *; }
-keep class * implements androidx.webkit.WebViewCompat$WebMessageListener { *; }

# Pertahankan komponen manifest & kelas inti persistensi latar belakang DrGemini
-keep class com.drtechn.drgemini.DrGeminiApp { *; }
-keep class com.drtechn.drgemini.MainActivity { *; }
-keep class com.drtechn.drgemini.service.KeepAliveService { *; }
-keep class com.drtechn.drgemini.webview.PersistentWebView { *; }
-keep class com.drtechn.drgemini.webview.PersistentWebViewManager { *; }
-keep class com.drtechn.drgemini.webview.SpoofScripts { *; }
-keep class com.drtechn.drgemini.webview.UserAgentHelper { *; }

# Pertahankan binding layout ViewBinding
-keepclassmembers class com.drtechn.drgemini.databinding.** {
    public static ** inflate(...);
    public static ** bind(...);
}

# Pertahankan Custom Tabs & SplashScreen
-keep class androidx.browser.customtabs.** { *; }
-keep class androidx.core.splashscreen.** { *; }

# Abaikan peringatan non-fatal desugaring Java 21 Record & boundary opsional
-dontwarn java.lang.Record
-dontwarn org.chromium.support_lib_boundary.**
-dontwarn androidx.webkit.**
