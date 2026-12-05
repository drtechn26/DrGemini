package com.drtechn.drgemini.webview;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.MutableContextWrapper;
import android.graphics.Color;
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
    public static final String GEMINI_URL = "https://gemini.google.com/app";

    private static final WebViewClient DETACHED_CLIENT = new WebViewClient() {
        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            return true;
        }
    };

    private static volatile PersistentWebViewManager sInstance;

    private PersistentWebView webView;
    private MutableContextWrapper contextWrapper;
    private DrGeminiBridge jsBridge;
    private ScriptHandler spoofScriptHandler;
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

        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                Set<String> allowedOrigins = new HashSet<>(Collections.singletonList("https://gemini.google.com"));
                spoofScriptHandler = WebViewCompat.addDocumentStartJavaScript(
                        wv,
                        SpoofScripts.VISIBILITY_SPOOF_AND_RAF_KEEPALIVE_JS,
                        allowedOrigins
                );
            }
        } catch (Throwable t) {
            Log.w(TAG, "DOCUMENT_START_SCRIPT registration failed; fallback JS injection will handle it", t);
        }

        jsBridge = new DrGeminiBridge(appContext);
        wv.addJavascriptInterface(jsBridge, "DrGeminiBridge");
    }

    public synchronized void applyRuntimePreferences(@NonNull Context appContext, @NonNull PrefManager prefs) {
        if (webView == null) return;
        boolean spoof = prefs.isSpoofVisibilityEnabled();
        webView.setSpoofVisibleInBackground(spoof);
        webView.evaluateJavascript(SpoofScripts.setSpoofToggleJs(spoof), null);
        UserAgentHelper.applyBrowserIdentity(appContext, webView.getSettings(), prefs.isDesktopModeEnabled());
    }

    public synchronized void saveDataUrlDirectly(String dataUrl, String fileName, String mimeType) {
        if (jsBridge != null) {
            jsBridge.saveBase64File(dataUrl, fileName, mimeType);
        }
    }

    public synchronized boolean isInitialUrlLoaded() {
        return initialUrlLoaded;
    }

    public synchronized void loadInitialIfNeeded() {
        if (webView != null && !initialUrlLoaded) {
            initialUrlLoaded = true;
            webView.loadUrl(GEMINI_URL);
        }
    }

    @Nullable
    public synchronized PersistentWebView getWebView() {
        return webView;
    }

    public synchronized void detachForActivityDestroy(@NonNull Activity activity) {
        if (webView == null) return;
        webView.setWebViewClient(DETACHED_CLIENT);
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
        fresh.loadUrl(lastUrl != null && lastUrl.startsWith("https://") ? lastUrl : GEMINI_URL);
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
            webView.removeJavascriptInterface("DrGeminiBridge");
            webView.setWebViewClient(DETACHED_CLIENT);
            webView.setWebChromeClient(null);
            webView.setDownloadListener(null);
            webView.destroy();
            webView = null;
        }
        if (jsBridge != null) {
            jsBridge.shutdown();
            jsBridge = null;
        }
        contextWrapper = null;
        initialUrlLoaded = false;
    }
}
