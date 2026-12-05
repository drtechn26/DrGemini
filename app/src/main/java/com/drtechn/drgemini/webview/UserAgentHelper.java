package com.drtechn.drgemini.webview;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.util.Log;
import android.webkit.WebSettings;

import androidx.webkit.UserAgentMetadata;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class UserAgentHelper {

    private static final String TAG = "UserAgentHelper";
    private static final Pattern CHROME_VERSION_PATTERN = Pattern.compile("Chrome/(\\d+)\\.(\\d+\\.\\d+\\.\\d+)");

    private UserAgentHelper() {
    }

    public static void applyBrowserIdentity(Context context, WebSettings settings, boolean desktopMode) {
        ChromeVersion version = detectChromiumVersion(context);

        final String userAgent;
        if (desktopMode) {
            userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                    + "AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/" + version.major + ".0.0.0 Safari/537.36";
        } else {
            userAgent = "Mozilla/5.0 (Linux; Android 10; K) "
                    + "AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/" + version.major + ".0.0.0 Mobile Safari/537.36";
        }

        settings.setUserAgentString(userAgent);

        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
                List<UserAgentMetadata.BrandVersion> brands = new ArrayList<>();
                brands.add(new UserAgentMetadata.BrandVersion.Builder()
                        .setBrand("Chromium")
                        .setMajorVersion(version.major)
                        .setFullVersion(version.full)
                        .build());
                brands.add(new UserAgentMetadata.BrandVersion.Builder()
                        .setBrand("Google Chrome")
                        .setMajorVersion(version.major)
                        .setFullVersion(version.full)
                        .build());
                brands.add(new UserAgentMetadata.BrandVersion.Builder()
                        .setBrand("Not-A.Brand")
                        .setMajorVersion("99")
                        .setFullVersion("99.0.0.0")
                        .build());

                UserAgentMetadata metadata = new UserAgentMetadata.Builder()
                        .setBrandVersionList(brands)
                        .setFullVersion(version.full)
                        .setPlatform(desktopMode ? "Windows" : "Android")
                        .setPlatformVersion(desktopMode ? "15.0.0" : Build.VERSION.RELEASE + ".0.0")
                        .setArchitecture(desktopMode ? "x86" : "")
                        .setModel("")
                        .setMobile(!desktopMode)
                        .setBitness(desktopMode ? 64 : UserAgentMetadata.BITNESS_DEFAULT)
                        .setWow64(false)
                        .build();

                WebSettingsCompat.setUserAgentMetadata(settings, metadata);
            }
        } catch (Throwable t) {
            Log.w(TAG, "setUserAgentMetadata skipped on this WebView implementation", t);
        }
    }

    private static ChromeVersion detectChromiumVersion(Context context) {
        try {
            PackageInfo pkg = WebViewCompat.getCurrentWebViewPackage(context);
            if (pkg != null && pkg.versionName != null && !pkg.versionName.isEmpty()) {
                String[] parts = pkg.versionName.split("\\.");
                if (parts.length >= 1 && parts[0].matches("\\d+")) {
                    return new ChromeVersion(parts[0], pkg.versionName);
                }
            }
        } catch (Throwable ignored) {
        }

        try {
            String defaultUa = WebSettings.getDefaultUserAgent(context);
            Matcher matcher = CHROME_VERSION_PATTERN.matcher(defaultUa);
            if (matcher.find()) {
                String major = matcher.group(1);
                String rest = matcher.group(2);
                if (major != null && rest != null) {
                    return new ChromeVersion(major, major + "." + rest);
                }
            }
        } catch (Throwable ignored) {
        }

        return new ChromeVersion("145", "145.0.0.0");
    }

    private record ChromeVersion(String major, String full) {
    }
}
