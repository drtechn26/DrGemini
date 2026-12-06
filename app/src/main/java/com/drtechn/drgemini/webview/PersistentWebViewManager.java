package com.drtechn.drgemini.webview;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.MutableContextWrapper;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.webkit.ScriptHandler;
import androidx.webkit.WebMessageCompat;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import com.drtechn.drgemini.bridge.DrGeminiBridge;
import com.drtechn.drgemini.config.PrefManager;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public final class PersistentWebViewManager {

    private static final String TAG = "PersistentWebViewMgr";
    public static final String GEMINI_ORIGIN = "https://gemini.google.com";
    public static final String GEMINI_URL = GEMINI_ORIGIN + "/app";
    private static final String BRIDGE_NAME = "DrGeminiBridge";

    private final WebViewClient detachedClient = new WebViewClient() {
        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            super.onPageStarted(view, url, favicon);
            updateActiveMainFrameUrl(url);
        }

        @Override
        public void onPageCommitVisible(WebView view, String url) {
            super.onPageCommitVisible(view, url);
            updateActiveMainFrameUrl(url);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            super.onPageFinished(view, url);
            updateActiveMainFrameUrl(url);
        }

        @Override
        public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
            super.doUpdateVisitedHistory(view, url, isReload);
            updateActiveMainFrameUrl(url);
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            trustedMainFrameActive = false;
            return true;
        }
    };

    private static volatile PersistentWebViewManager sInstance;

    private PersistentWebView webView;
    private MutableContextWrapper contextWrapper;
    private DrGeminiBridge jsBridge;
    private ScriptHandler spoofScriptHandler;
    private volatile boolean trustedMainFrameActive = false;
    private boolean webMessageListenerAttached = false;
    private boolean legacyJsInterfaceAttached = false;
    private boolean initialUrlLoaded = false;

    private PersistentWebViewManager() {
    }

    public static PersistentWebViewManager getInstance() {
        if (sInstance == null) {
            synchronized (PersistentWebViewManager.class) {
                if (sInstance == null) {
                    sInstance = new PersistentWebViewManager();
                }
            }
        }
        return sInstance;
    }

    public static boolean isAllowedBridgeOrigin(@Nullable Uri uri) {
        if (uri == null) {
            return false;
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        String authority = uri.getAuthority();
        String encodedAuthority = uri.getEncodedAuthority();
        String userInfo = uri.getUserInfo();
        int port = uri.getPort();
        if (userInfo != null) {
            return false;
        }
        if (authority == null
                || (!"gemini.google.com".equalsIgnoreCase(authority)
                && !"gemini.google.com:443".equalsIgnoreCase(authority))) {
            return false;
        }
        if (encodedAuthority != null
                && !"gemini.google.com".equalsIgnoreCase(encodedAuthority)
                && !"gemini.google.com:443".equalsIgnoreCase(encodedAuthority)) {
            return false;
        }
        return "https".equalsIgnoreCase(scheme)
                && "gemini.google.com".equalsIgnoreCase(host)
                && (port == -1 || port == 443);
    }

    public static boolean isAllowedBridgeUrl(@Nullable String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        try {
            return isAllowedBridgeOrigin(Uri.parse(url));
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isAllowedBlobUrl(@Nullable String url) {
        if (url == null || !url.regionMatches(true, 0, "blob:", 0, 5)) {
            return false;
        }
        return isAllowedBridgeUrl(url.substring(5));
    }

    public void updateActiveMainFrameUrl(@Nullable String url) {
        this.trustedMainFrameActive = isAllowedBridgeUrl(url);
    }

    @NonNull
    public synchronized PersistentWebView attachOrCreate(
            @NonNull Activity activity,
            @NonNull ViewGroup container,
            @NonNull PrefManager prefs
    ) {
        if (webView == null) {
            contextWrapper = new MutableContextWrapper(activity);
            webView = new PersistentWebView(contextWrapper);
            configureWebView(activity.getApplicationContext(), webView, prefs);
        } else if (contextWrapper != null) {
            contextWrapper.setBaseContext(activity);
            applyRuntimePreferences(activity.getApplicationContext(), prefs);
            updateActiveMainFrameUrl(webView.getUrl());
        }

        ViewParent parent = webView.getParent();
        if (parent != container) {
            if (parent instanceof ViewGroup oldParent) {
                oldParent.removeView(webView);
            }
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
            );
            container.addView(webView, params);
        }

        webView.ensureActiveForBackground();
        return webView;
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView(
            @NonNull Context appContext,
            @NonNull PersistentWebView wv,
            @NonNull PrefManager prefs
    ) {
        wv.setBackgroundColor(Color.TRANSPARENT);
        wv.setLayerType(View.LAYER_TYPE_NONE, null);
        wv.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        wv.setVerticalScrollBarEnabled(true);
        wv.setHorizontalScrollBarEnabled(false);
        wv.setFocusable(true);
        wv.setFocusableInTouchMode(true);

        wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        wv.setSpoofVisibleInBackground(prefs.isSpoofVisibilityEnabled());

        WebSettings settings = wv.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setOffscreenPreRaster(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);

        UserAgentHelper.applyBrowserIdentity(appContext, settings, prefs.isDesktopModeEnabled());

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(wv, true);

        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, true);
            }
        } catch (Throwable t) {
            Log.w(TAG, "ALGORITHMIC_DARKENING skipped", t);
        }

        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.BACK_FORWARD_CACHE)) {
                WebSettingsCompat.setBackForwardCacheEnabled(settings, true);
            }
        } catch (Throwable t) {
            Log.w(TAG, "BACK_FORWARD_CACHE skipped", t);
        }

        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)) {
                WebSettingsCompat.setWebAuthenticationSupport(
                        settings,
                        WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_APP
                );
            }
        } catch (Throwable t) {
            Log.w(TAG, "WEB_AUTHENTICATION skipped", t);
        }

        Set<String> allowedOrigins = new HashSet<>(Collections.singletonList(GEMINI_ORIGIN));

        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                spoofScriptHandler = WebViewCompat.addDocumentStartJavaScript(
                        wv,
                        SpoofScripts.VISIBILITY_SPOOF_AND_RAF_KEEPALIVE_JS,
                        allowedOrigins
                );
            }
        } catch (Throwable t) {
            Log.w(TAG, "DOCUMENT_START_SCRIPT registration failed; fallback JS injection will handle it", t);
        }

        jsBridge = new DrGeminiBridge(appContext, () -> trustedMainFrameActive);
        boolean scopedBridgeAttached = false;
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                WebViewCompat.addWebMessageListener(
                        wv,
                        BRIDGE_NAME,
                        allowedOrigins,
                        (view, message, sourceOrigin, isMainFrame, replyProxy) -> {
                            if (!isMainFrame || !isAllowedBridgeOrigin(sourceOrigin)) {
                                return;
                            }
                            // getData() melempar IllegalStateException untuk pesan ArrayBuffer;
                            // protokol bridge hanya memakai string, jadi abaikan tipe lain.
                            if (message.getType() != WebMessageCompat.TYPE_STRING) {
                                return;
                            }
                            DrGeminiBridge bridge;
                            synchronized (PersistentWebViewManager.this) {
                                bridge = jsBridge;
                            }
                            if (bridge != null) {
                                try {
                                    bridge.handleWebMessage(message.getData(), replyProxy::postMessage);
                                } catch (Throwable t) {
                                    Log.w(TAG, "Bridge WebMessage handling failed", t);
                                }
                            }
                        }
                );
                webMessageListenerAttached = true;
                scopedBridgeAttached = true;
            }
        } catch (Throwable t) {
            Log.w(TAG, "WEB_MESSAGE_LISTENER unavailable; falling back to token-gated JavascriptInterface", t);
        }

        if (!scopedBridgeAttached) {
            wv.addJavascriptInterface(jsBridge, BRIDGE_NAME);
            legacyJsInterfaceAttached = true;
        }
    }

    public synchronized void applyRuntimePreferences(@NonNull Context appContext, @NonNull PrefManager prefs) {
        if (webView == null) return;
        boolean spoof = prefs.isSpoofVisibilityEnabled();
        webView.setSpoofVisibleInBackground(spoof);
        webView.evaluateJavascript(SpoofScripts.setSpoofToggleJs(spoof), null);
        UserAgentHelper.applyBrowserIdentity(appContext, webView.getSettings(), prefs.isDesktopModeEnabled());
    }

    @Nullable
    public synchronized String authorizeBlobDownload(String fileName, String mimeType) {
        if (jsBridge == null || !trustedMainFrameActive) {
            return null;
        }
        return jsBridge.issueDownloadToken(fileName, mimeType);
    }

    public synchronized void abortBlobDownload(@Nullable String token) {
        if (jsBridge != null && token != null) {
            jsBridge.abortBlobSave(token);
        }
    }

    public synchronized boolean saveDataUrlDirectly(String dataUrl, String fileName, String mimeType) {
        if (jsBridge == null || !trustedMainFrameActive) {
            return false;
        }
        return jsBridge.saveDataUrl(dataUrl, fileName, mimeType);
    }

    public synchronized boolean isInitialUrlLoaded() {
        return initialUrlLoaded;
    }

    public synchronized void loadInitialIfNeeded() {
        if (webView != null && !initialUrlLoaded) {
            initialUrlLoaded = true;
            trustedMainFrameActive = true;
            webView.loadUrl(GEMINI_URL);
        }
    }

    @Nullable
    public synchronized PersistentWebView getWebView() {
        return webView;
    }

    public synchronized void detachForActivityDestroy(@NonNull Activity activity) {
        if (webView == null) return;
        webView.setWebViewClient(detachedClient);
        webView.setWebChromeClient(null);
        webView.setDownloadListener(null);

        ViewParent parent = webView.getParent();
        if (parent instanceof ViewGroup vg) {
            vg.removeView(webView);
        }
        if (contextWrapper != null) {
            contextWrapper.setBaseContext(activity.getApplicationContext());
        }
    }

    @NonNull
    public synchronized PersistentWebView recreateAfterRendererCrash(
            @NonNull Activity activity,
            @NonNull ViewGroup container,
            @NonNull PrefManager prefs,
            @Nullable String lastUrl
    ) {
        destroyPermanently();
        PersistentWebView fresh = attachOrCreate(activity, container, prefs);
        initialUrlLoaded = true;
        String targetUrl = lastUrl != null && lastUrl.startsWith("https://") ? lastUrl : GEMINI_URL;
        updateActiveMainFrameUrl(targetUrl);
        fresh.loadUrl(targetUrl);
        return fresh;
    }

    public synchronized void destroyPermanently() {
        if (spoofScriptHandler != null) {
            try {
                spoofScriptHandler.remove();
            } catch (Throwable ignored) {
            }
            spoofScriptHandler = null;
        }
        if (webView != null) {
            try {
                CookieManager.getInstance().flush();
            } catch (Throwable ignored) {
            }
            webView.markTearingDown();
            ViewParent parent = webView.getParent();
            if (parent instanceof ViewGroup vg) {
                vg.removeView(webView);
            }
            webView.stopLoading();
            if (webMessageListenerAttached) {
                try {
                    WebViewCompat.removeWebMessageListener(webView, BRIDGE_NAME);
                } catch (Throwable ignored) {
                }
                webMessageListenerAttached = false;
            }
            if (legacyJsInterfaceAttached) {
                try {
                    webView.removeJavascriptInterface(BRIDGE_NAME);
                } catch (Throwable ignored) {
                }
                legacyJsInterfaceAttached = false;
            }
            webView.setWebViewClient(detachedClient);
            webView.setWebChromeClient(null);
            webView.setDownloadListener(null);
            webView.destroy();
            webView = null;
        }
        if (jsBridge != null) {
            jsBridge.shutdown();
            jsBridge = null;
        }
        trustedMainFrameActive = false;
        contextWrapper = null;
        initialUrlLoaded = false;
    }
}
