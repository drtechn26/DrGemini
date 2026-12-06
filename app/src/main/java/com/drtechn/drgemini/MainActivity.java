package com.drtechn.drgemini;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.browser.customtabs.CustomTabsIntent;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.splashscreen.SplashScreen;
import androidx.core.view.ViewCompat;
import androidx.core.view.ViewGroupCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.drtechn.drgemini.config.LocaleHelper;
import com.drtechn.drgemini.config.PrefManager;
import com.drtechn.drgemini.databinding.ActivityMainBinding;
import com.drtechn.drgemini.databinding.BottomSheetControlsBinding;
import com.drtechn.drgemini.service.KeepAliveService;
import com.drtechn.drgemini.webview.PersistentWebView;
import com.drtechn.drgemini.webview.PersistentWebViewManager;
import com.drtechn.drgemini.webview.SpoofScripts;
import com.drtechn.drgemini.webview.UserAgentHelper;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends AppCompatActivity {

    private static final String TAG = "MainActivity";
    private static final long MAX_SPLASH_HOLD_MS = 1200L;
    private static final long CAPTURE_RETENTION_MS = 24L * 60L * 60L * 1000L;
    // WeakReference: penanda instance foreground tanpa menahan Activity (hindari StaticFieldLeak)
    private static WeakReference<MainActivity> sForegroundInstance = new WeakReference<>(null);

    private ActivityMainBinding binding;
    private PrefManager prefs;
    private PersistentWebView webView;

    private long launchStartUptimeMs;
    private volatile boolean isFirstFrameCommitted = false;
    private boolean exitingCleanly = false;

    private ValueCallback<Uri[]> pendingFileCallback;
    private Uri pendingCameraOutputUri;
    private WebChromeClient.FileChooserParams pendingCameraChooserParams;
    private PermissionRequest pendingWebPermissionRequest;
    private String pendingSharedText;

    private View customFullscreenView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private Dialog activePopupDialog;
    private WebView activePopupWebView;
    private Dialog activeControlDialog;

    private ActivityResultLauncher<Intent> fileChooserLauncher;
    private ActivityResultLauncher<String> notificationPermissionLauncher;
    private ActivityResultLauncher<String[]> webPermissionLauncher;
    private ActivityResultLauncher<String> cameraCapturePermissionLauncher;
    private ActivityResultLauncher<Intent> saveFileLauncher;

    private PendingDownload pendingDownload;
    private boolean batteryPromptShownThisSession = false;
    private final ExecutorService downloadExecutor = Executors.newSingleThreadExecutor();

    private record PendingDownload(String url, String userAgent, String fileName, String mimeType) {
    }

    private final BroadcastReceiver serviceControlReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent != null && KeepAliveService.BROADCAST_EXIT_APP.equals(intent.getAction())) {
                exitingCleanly = true;
                finishAndRemoveTask();
            }
        }
    };

    private Context loc() {
        return LocaleHelper.wrap(this);
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        SplashScreen splashScreen = SplashScreen.installSplashScreen(this);
        launchStartUptimeMs = SystemClock.uptimeMillis();
        super.onCreate(savedInstanceState);

        WindowCompat.enableEdgeToEdge(getWindow());
        prefs = new PrefManager(this);
        handleIncomingIntent(getIntent());

        if (PersistentWebViewManager.getInstance().isInitialUrlLoaded()) {
            isFirstFrameCommitted = true;
        }
        splashScreen.setKeepOnScreenCondition(
                () -> !isFirstFrameCommitted
                        && (SystemClock.uptimeMillis() - launchStartUptimeMs) < MAX_SPLASH_HOLD_MS
        );

        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        binding.edgeControlPill.setContentDescription(loc().getString(R.string.pill_content_desc));

        setupSystemBarsAndInsets();
        applyKeepScreenOnFlag();
        registerActivityResultLaunchers();
        registerServiceBroadcastReceiver();
        setupBackNavigation();
        setupEdgeControlPill();

        attachWebView();
        ensureKeepAliveServiceRunning();
        requestNotificationPermissionIfNeeded();
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
        updateEdgePillVisibility();
        deliverPendingSharedTextIfReady();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        syncSystemBarAppearance(newConfig);
        Context themedCtx = createConfigurationContext(newConfig);
        int bgColor = ContextCompat.getColor(themedCtx, R.color.surface_bg);
        binding.rootContainer.setBackgroundColor(bgColor);
        binding.webviewContainer.setBackgroundColor(bgColor);
    }

    private void handleIncomingIntent(@Nullable Intent intent) {
        if (intent == null) return;

        if (intent.getBooleanExtra(KeepAliveService.EXTRA_SHOW_PILL, false)) {
            prefs.setShowEdgePill(true);
            intent.removeExtra(KeepAliveService.EXTRA_SHOW_PILL);
        }

        String action = intent.getAction();
        String incomingText = null;
        if (Intent.ACTION_SEND.equals(action) && "text/plain".equals(intent.getType())) {
            incomingText = intent.getStringExtra(Intent.EXTRA_TEXT);
        } else if (Intent.ACTION_PROCESS_TEXT.equals(action)) {
            CharSequence seq = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);
            if (seq != null) {
                incomingText = seq.toString();
            }
        }

        if (incomingText != null && !incomingText.trim().isEmpty()) {
            pendingSharedText = incomingText.trim();
            intent.setAction(Intent.ACTION_MAIN);
            intent.removeExtra(Intent.EXTRA_TEXT);
            intent.removeExtra(Intent.EXTRA_PROCESS_TEXT);
        }
    }

    private void deliverPendingSharedTextIfReady() {
        if (pendingSharedText == null || pendingSharedText.isEmpty() || webView == null) {
            return;
        }
        String currentUrl = webView.getUrl();
        if (!PersistentWebViewManager.isAllowedBridgeUrl(currentUrl)) {
            return;
        }
        String textToSend = pendingSharedText;
        pendingSharedText = null;

        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("DrGemini Shared Text", textToSend));
        }
        webView.postDelayed(() -> {
            if (webView != null) {
                webView.evaluateJavascript(SpoofScripts.buildInsertTextJs(textToSend), null);
            }
        }, 350L);
        Toast.makeText(this, loc().getString(R.string.toast_shared_text_ready), Toast.LENGTH_SHORT).show();
    }

    private void setupSystemBarsAndInsets() {
        syncSystemBarAppearance(getResources().getConfiguration());

        ViewGroupCompat.installCompatInsetsDispatch(binding.getRoot());
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer, (v, windowInsets) -> {
            Insets sysBars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout()
            );
            Insets ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime());

            int bottomPadding = Math.max(sysBars.bottom, ime.bottom);
            binding.webviewContainer.setPadding(sysBars.left, sysBars.top, sysBars.right, bottomPadding);
            binding.topProgressBar.setTranslationY(sysBars.top);
            return WindowInsetsCompat.CONSUMED;
        });
    }

    private void syncSystemBarAppearance(@NonNull Configuration config) {
        boolean isNight = (config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        controller.setAppearanceLightStatusBars(!isNight);
        controller.setAppearanceLightNavigationBars(!isNight);
    }

    private void applyKeepScreenOnFlag() {
        if (prefs.isKeepScreenOn()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void registerActivityResultLaunchers() {
        fileChooserLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    ValueCallback<Uri[]> callback = pendingFileCallback;
                    pendingFileCallback = null;
                    if (callback == null) return;

                    Uri[] results = null;
                    if (result.getResultCode() == Activity.RESULT_OK) {
                        Intent data = result.getData();
                        if (data == null || (data.getData() == null && data.getClipData() == null)) {
                            if (pendingCameraOutputUri != null) {
                                results = new Uri[]{pendingCameraOutputUri};
                            }
                        } else if (data.getClipData() != null) {
                            ClipData clipData = data.getClipData();
                            int count = clipData.getItemCount();
                            results = new Uri[count];
                            for (int i = 0; i < count; i++) {
                                results[i] = clipData.getItemAt(i).getUri();
                            }
                        } else if (data.getData() != null) {
                            results = new Uri[]{data.getData()};
                        }
                    }
                    pendingCameraOutputUri = null;
                    callback.onReceiveValue(results);
                }
        );

        notificationPermissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(),
                granted -> {
                    if (granted && prefs.isKeepAliveEnabled()) {
                        KeepAliveService.start(this);
                    }
                    promptBatteryOptimizationIfNeeded();
                }
        );

        saveFileLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    PendingDownload pending = pendingDownload;
                    pendingDownload = null;
                    if (pending == null) return;
                    if (result.getResultCode() == Activity.RESULT_OK
                            && result.getData() != null
                            && result.getData().getData() != null) {
                        downloadUrlToUri(pending, result.getData().getData());
                    } else {
                        Toast.makeText(this, loc().getString(R.string.toast_download_cancelled), Toast.LENGTH_SHORT).show();
                    }
                }
        );

        webPermissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestMultiplePermissions(),
                grantMap -> {
                    PermissionRequest req = pendingWebPermissionRequest;
                    pendingWebPermissionRequest = null;
                    if (req == null) return;

                    List<String> grantedResources = new ArrayList<>();
                    for (String res : req.getResources()) {
                        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res)
                                && Boolean.TRUE.equals(grantMap.get(Manifest.permission.RECORD_AUDIO))) {
                            grantedResources.add(res);
                        } else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res)
                                && Boolean.TRUE.equals(grantMap.get(Manifest.permission.CAMERA))) {
                            grantedResources.add(res);
                        } else if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID.equals(res)) {
                            grantedResources.add(res);
                        }
                    }

                    if (!grantedResources.isEmpty()) {
                        req.grant(grantedResources.toArray(new String[0]));
                    } else {
                        req.deny();
                    }
                }
        );

        cameraCapturePermissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(),
                granted -> {
                    WebChromeClient.FileChooserParams params = pendingCameraChooserParams;
                    pendingCameraChooserParams = null;
                    if (pendingFileCallback != null && params != null) {
                        launchFileChooserInternal(params, granted);
                    }
                }
        );
    }

    private void registerServiceBroadcastReceiver() {
        IntentFilter filter = new IntentFilter(KeepAliveService.BROADCAST_EXIT_APP);
        ContextCompat.registerReceiver(this, serviceControlReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    private void setupBackNavigation() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (customFullscreenView != null) {
                    exitFullscreenVideo();
                } else if (activePopupDialog != null && activePopupDialog.isShowing()) {
                    dismissPopupDialog();
                } else if (webView != null && webView.canGoBack()) {
                    webView.goBack();
                } else {
                    moveTaskToBack(true);
                }
            }
        });
    }

    @SuppressLint("ClickableViewAccessibility")
    private void setupEdgeControlPill() {
        updateEdgePillVisibility();

        binding.edgeControlPill.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l > 0 && b - t > 0) {
                ViewCompat.setSystemGestureExclusionRects(
                        v,
                        Collections.singletonList(new Rect(0, 0, r - l, b - t))
                );
            }
        });

        binding.rootContainer.post(() -> {
            int parentHeight = binding.rootContainer.getHeight();
            if (parentHeight > 0) {
                float targetY = parentHeight * prefs.getPillYRatio();
                binding.edgeControlPill.setY(clampPillY(targetY));
            }
        });

        final float[] touchDownY = new float[1];
        final float[] pillStartY = new float[1];
        final boolean[] isDragging = new boolean[1];
        final int touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();

        binding.edgeControlPill.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    touchDownY[0] = event.getRawY();
                    pillStartY[0] = v.getY();
                    isDragging[0] = false;
                    v.setAlpha(0.95f);
                    return true;
                }
                case MotionEvent.ACTION_MOVE -> {
                    float dy = event.getRawY() - touchDownY[0];
                    if (Math.abs(dy) > touchSlop) {
                        isDragging[0] = true;
                        v.setY(clampPillY(pillStartY[0] + dy));
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.setAlpha(0.45f);
                    if (isDragging[0]) {
                        int parentH = binding.rootContainer.getHeight();
                        if (parentH > 0) {
                            prefs.setPillYRatio(v.getY() / (float) parentH);
                        }
                    } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                        openControlBottomSheet();
                    }
                    return true;
                }
                default -> {
                    return false;
                }
            }
        });
    }

    private float clampPillY(float rawY) {
        int parentH = binding.rootContainer.getHeight();
        int pillH = binding.edgeControlPill.getHeight();
        float min = Math.max(80f, parentH * 0.10f);
        float max = Math.max(min + 1f, parentH - pillH - 120f);
        return Math.max(min, Math.min(max, rawY));
    }

    private void updateEdgePillVisibility() {
        binding.edgeControlPill.setVisibility(prefs.isShowEdgePill() ? View.VISIBLE : View.GONE);
    }

    private void attachWebView() {
        PersistentWebViewManager manager = PersistentWebViewManager.getInstance();
        webView = manager.attachOrCreate(this, binding.webviewContainer, prefs);
        bindWebViewClients(webView);
        manager.loadInitialIfNeeded();
    }

    private void bindWebViewClients(@NonNull PersistentWebView wv) {
        wv.setWebViewClient(new GeminiWebViewClient());
        wv.setWebChromeClient(new GeminiWebChromeClient());
        wv.setDownloadListener((url, userAgent, contentDisposition, mimetype, contentLength) ->
                handleDownload(wv, wv.getUrl(), url, userAgent, contentDisposition, mimetype));
    }

    private void ensureKeepAliveServiceRunning() {
        if (prefs.isKeepAliveEnabled() && !KeepAliveService.isRunning()) {
            boolean started = KeepAliveService.start(this);
            if (!started) {
                Toast.makeText(this, loc().getString(R.string.toast_fgs_failed), Toast.LENGTH_LONG).show();
            }
        }
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
            return;
        }
        binding.rootContainer.postDelayed(this::promptBatteryOptimizationIfNeeded, 450L);
    }

    private void promptBatteryOptimizationIfNeeded() {
        if (batteryPromptShownThisSession || isFinishing() || isDestroyed() || isBatteryOptimizationIgnored()) {
            return;
        }
        batteryPromptShownThisSession = true;
        requestIgnoreBatteryOptimizations();
    }

    private boolean isBatteryOptimizationIgnored() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    @SuppressLint("BatteryLife")
    private void requestIgnoreBatteryOptimizations() {
        try {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Throwable ignored) {
                Toast.makeText(this, loc().getString(R.string.toast_battery_manual), Toast.LENGTH_LONG).show();
            }
        }
    }

    private void openControlBottomSheet() {
        if (activeControlDialog != null && activeControlDialog.isShowing()) {
            return;
        }

        Dialog dialog = new Dialog(this, R.style.Theme_DrGemini_FlatBottomDialog);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        BottomSheetControlsBinding sheet = BottomSheetControlsBinding.inflate(getLayoutInflater());
        dialog.setContentView(sheet.getRoot());
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnDismissListener(d -> activeControlDialog = null);

        sheet.switchKeepAlive.setChecked(prefs.isKeepAliveEnabled());
        sheet.switchSpoofVisibility.setChecked(prefs.isSpoofVisibilityEnabled());
        sheet.switchDesktopMode.setChecked(prefs.isDesktopModeEnabled());
        sheet.switchKeepScreenOn.setChecked(prefs.isKeepScreenOn());
        refreshControlSheetText(sheet);

        sheet.btnLangEn.setOnClickListener(v -> applyLanguageChange(LocaleHelper.LANG_EN, sheet));
        sheet.btnLangId.setOnClickListener(v -> applyLanguageChange(LocaleHelper.LANG_ID, sheet));

        sheet.btnBatteryOptimization.setOnClickListener(v -> {
            dialog.dismiss();
            requestIgnoreBatteryOptimizations();
        });

        sheet.switchKeepAlive.setOnCheckedChangeListener((buttonView, isChecked) -> {
            prefs.setKeepAliveEnabled(isChecked);
            if (isChecked) {
                if (!KeepAliveService.start(this)) {
                    Toast.makeText(this, loc().getString(R.string.toast_fgs_failed), Toast.LENGTH_LONG).show();
                }
            } else {
                KeepAliveService.stop(this);
            }
            refreshControlSheetText(sheet);
            sheet.getRoot().postDelayed(() -> {
                if (dialog.isShowing()) {
                    refreshControlSheetText(sheet);
                }
            }, 300L);
        });

        sheet.switchSpoofVisibility.setOnCheckedChangeListener((buttonView, isChecked) -> {
            prefs.setSpoofVisibilityEnabled(isChecked);
            PersistentWebViewManager.getInstance().applyRuntimePreferences(getApplicationContext(), prefs);
            refreshControlSheetText(sheet);
        });

        sheet.switchDesktopMode.setOnCheckedChangeListener((buttonView, isChecked) -> {
            prefs.setDesktopModeEnabled(isChecked);
            PersistentWebViewManager.getInstance().applyRuntimePreferences(getApplicationContext(), prefs);
            if (webView != null) {
                webView.reload();
            }
            dialog.dismiss();
        });

        sheet.switchKeepScreenOn.setOnCheckedChangeListener((buttonView, isChecked) -> {
            prefs.setKeepScreenOn(isChecked);
            applyKeepScreenOnFlag();
        });

        sheet.btnNewChat.setOnClickListener(v -> {
            if (webView != null) {
                webView.loadUrl(PersistentWebViewManager.GEMINI_URL);
            }
            dialog.dismiss();
        });

        sheet.btnReload.setOnClickListener(v -> {
            if (webView != null) {
                webView.reload();
            }
            dialog.dismiss();
        });

        sheet.btnCopyUrl.setOnClickListener(v -> {
            String url = webView != null && webView.getUrl() != null
                    ? webView.getUrl()
                    : PersistentWebViewManager.GEMINI_URL;
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Gemini URL", url));
                Toast.makeText(this, loc().getString(R.string.toast_url_copied), Toast.LENGTH_SHORT).show();
            }
            dialog.dismiss();
        });

        sheet.btnClearCache.setOnClickListener(v -> {
            if (webView != null) {
                webView.clearCache(true);
                Toast.makeText(this, loc().getString(R.string.toast_cache_cleared), Toast.LENGTH_SHORT).show();
            }
            dialog.dismiss();
        });

        sheet.btnHidePill.setOnClickListener(v -> {
            prefs.setShowEdgePill(false);
            updateEdgePillVisibility();
            Toast.makeText(this, loc().getString(R.string.toast_pill_hidden), Toast.LENGTH_LONG).show();
            dialog.dismiss();
        });

        sheet.btnExitApp.setOnClickListener(v -> {
            dialog.dismiss();
            exitingCleanly = true;
            if (sForegroundInstance.get() == this) {
                sForegroundInstance = new WeakReference<>(null);
            }
            KeepAliveService.setAppInForeground(false);
            KeepAliveService.stop(this);
            PersistentWebViewManager.getInstance().destroyPermanently();
            finishAndRemoveTask();
        });

        activeControlDialog = dialog;
        dialog.show();

        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.getDecorView().setPadding(0, 0, 0, 0);
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setGravity(Gravity.BOTTOM);
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.dimAmount = 0.45f;
            window.setAttributes(lp);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
    }

    private void applyLanguageChange(@NonNull String newLang, @NonNull BottomSheetControlsBinding sheet) {
        if (newLang.equalsIgnoreCase(prefs.getAppLanguage())) {
            return;
        }
        prefs.setAppLanguage(newLang);
        KeepAliveService.refreshLanguage(this);
        binding.edgeControlPill.setContentDescription(loc().getString(R.string.pill_content_desc));
        refreshControlSheetText(sheet);
    }

    private void refreshControlSheetText(@NonNull BottomSheetControlsBinding sheet) {
        Context l = loc();
        boolean isEn = !LocaleHelper.LANG_ID.equalsIgnoreCase(prefs.getAppLanguage());
        boolean serviceRunning = KeepAliveService.isRunning();
        boolean lockHeld = KeepAliveService.isWakeLockHeld();
        boolean batteryExempt = isBatteryOptimizationIgnored();

        sheet.tvPanelTitle.setText(l.getString(R.string.control_panel_title));

        sheet.btnLangEn.setBackgroundResource(isEn ? R.drawable.bg_btn_primary_box : R.drawable.bg_btn_box);
        sheet.btnLangEn.setTextColor(ContextCompat.getColor(
                this, isEn ? R.color.text_on_accent : R.color.text_primary));
        sheet.btnLangId.setBackgroundResource(!isEn ? R.drawable.bg_btn_primary_box : R.drawable.bg_btn_box);
        sheet.btnLangId.setTextColor(ContextCompat.getColor(
                this, !isEn ? R.color.text_on_accent : R.color.text_primary));

        sheet.tvStatusSummary.setText(l.getString(
                R.string.status_summary,
                l.getString(serviceRunning ? R.string.status_active : R.string.status_inactive),
                l.getString(lockHeld ? R.string.status_on : R.string.status_off),
                l.getString(prefs.isSpoofVisibilityEnabled() ? R.string.status_on : R.string.status_off),
                l.getString(prefs.isDesktopModeEnabled() ? R.string.mode_desktop : R.string.mode_mobile)
        ));

        sheet.tvBatteryStatus.setText(l.getString(
                batteryExempt ? R.string.battery_unrestricted : R.string.battery_restricted
        ));
        sheet.tvBatteryStatus.setTextColor(ContextCompat.getColor(
                this, batteryExempt ? R.color.accent_ok : R.color.text_danger
        ));
        sheet.btnBatteryOptimization.setVisibility(batteryExempt ? View.GONE : View.VISIBLE);
        sheet.btnBatteryOptimization.setText(l.getString(R.string.btn_battery_unrestricted));

        sheet.switchKeepAlive.setText(l.getString(R.string.switch_keep_alive));
        sheet.switchSpoofVisibility.setText(l.getString(R.string.switch_spoof_visibility));
        sheet.switchDesktopMode.setText(l.getString(R.string.switch_desktop_mode));
        sheet.switchKeepScreenOn.setText(l.getString(R.string.switch_keep_screen_on));

        sheet.btnNewChat.setText(l.getString(R.string.btn_new_chat));
        sheet.btnReload.setText(l.getString(R.string.btn_reload));
        sheet.btnCopyUrl.setText(l.getString(R.string.btn_copy_url));
        sheet.btnClearCache.setText(l.getString(R.string.btn_clear_cache));
        sheet.btnHidePill.setText(l.getString(R.string.btn_hide_pill));
        sheet.btnExitApp.setText(l.getString(R.string.btn_exit_app));
    }

    private void handleDownload(
            @Nullable WebView sourceView,
            @Nullable String sourceUrl,
            String url,
            String userAgent,
            String contentDisposition,
            String mimetype
    ) {
        if (url == null || url.isEmpty()) return;

        String fileName = extractFileName(url, contentDisposition, mimetype);
        String resolvedMime = inferMimeType(fileName, mimetype);

        if (url.regionMatches(true, 0, "blob:", 0, 5)) {
            if (sourceView == webView
                    && webView != null
                    && PersistentWebViewManager.isAllowedBridgeUrl(sourceUrl)
                    && PersistentWebViewManager.isAllowedBlobUrl(url)) {
                PersistentWebViewManager manager = PersistentWebViewManager.getInstance();
                manager.updateActiveMainFrameUrl(sourceUrl);
                String token = manager.authorizeBlobDownload(fileName, resolvedMime);
                if (token != null) {
                    Context appCtx = getApplicationContext();
                    String preparingMsg = loc().getString(R.string.toast_preparing_download);
                    webView.evaluateJavascript(
                            SpoofScripts.buildBlobDownloadJs(url, token, resolvedMime),
                            result -> {
                                if ("\"STARTED\"".equals(result)) {
                                    Toast.makeText(appCtx, preparingMsg, Toast.LENGTH_SHORT).show();
                                } else {
                                    manager.abortBlobDownload(token);
                                }
                            }
                    );
                    return;
                }
            }
            Toast.makeText(this, loc().getString(R.string.toast_download_start_failed), Toast.LENGTH_SHORT).show();
            return;
        }
        if (url.regionMatches(true, 0, "data:", 0, 5)) {
            if (sourceView == webView
                    && webView != null
                    && PersistentWebViewManager.isAllowedBridgeUrl(sourceUrl)) {
                PersistentWebViewManager manager = PersistentWebViewManager.getInstance();
                manager.updateActiveMainFrameUrl(sourceUrl);
                if (manager.saveDataUrlDirectly(url, fileName, resolvedMime)) {
                    Toast.makeText(this, loc().getString(R.string.toast_saving_download), Toast.LENGTH_SHORT).show();
                    return;
                }
            }
            Toast.makeText(this, loc().getString(R.string.toast_download_start_failed), Toast.LENGTH_SHORT).show();
            return;
        }

        if (sourceView == webView && webView != null) {
            PersistentWebViewManager.getInstance().updateActiveMainFrameUrl(sourceUrl);
        }

        try {
            CookieManager.getInstance().flush();
        } catch (Throwable ignored) {
        }

        String effectiveUa = (userAgent != null && !userAgent.isEmpty())
                ? userAgent
                : (webView != null ? webView.getSettings().getUserAgentString() : "");
        pendingDownload = new PendingDownload(url, effectiveUa, fileName, resolvedMime);

        try {
            Intent createIntent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            createIntent.addCategory(Intent.CATEGORY_OPENABLE);
            createIntent.setType(resolvedMime);
            createIntent.putExtra(Intent.EXTRA_TITLE, fileName);
            saveFileLauncher.launch(createIntent);
        } catch (Throwable t) {
            Log.w(TAG, "ACTION_CREATE_DOCUMENT unavailable, fallback to DownloadManager", t);
            pendingDownload = null;
            enqueueFallbackDownloadManager(url, effectiveUa, fileName, resolvedMime);
        }
    }

    private void downloadUrlToUri(@NonNull PendingDownload pending, @NonNull Uri targetUri) {
        Context appCtx = getApplicationContext();
        Handler mainHandler = new Handler(Looper.getMainLooper());
        Toast.makeText(appCtx, loc().getString(R.string.toast_downloading, pending.fileName()), Toast.LENGTH_SHORT).show();

        downloadExecutor.execute(() -> {
            HttpURLConnection conn = null;
            Context bgLoc = LocaleHelper.wrap(appCtx);
            try {
                URL currentUrl = new URL(pending.url());
                boolean ready = false;
                for (int hops = 0; hops < 10; hops++) {
                    conn = (HttpURLConnection) currentUrl.openConnection();
                    conn.setInstanceFollowRedirects(false);
                    conn.setConnectTimeout(20000);
                    conn.setReadTimeout(60000);
                    conn.setRequestMethod("GET");
                    if (pending.userAgent() != null && !pending.userAgent().isEmpty()) {
                        conn.setRequestProperty("User-Agent", pending.userAgent());
                    }
                    conn.setRequestProperty("Referer", PersistentWebViewManager.GEMINI_URL);
                    conn.setRequestProperty("Accept", "*/*");

                    String cookies = CookieManager.getInstance().getCookie(currentUrl.toString());
                    String host = currentUrl.getHost() != null ? currentUrl.getHost().toLowerCase() : "";
                    if ((cookies == null || cookies.isEmpty())
                            && (host.equals("google.com") || host.endsWith(".google.com"))) {
                        cookies = CookieManager.getInstance().getCookie(PersistentWebViewManager.GEMINI_URL);
                    }
                    if (cookies != null && !cookies.isEmpty()) {
                        conn.setRequestProperty("Cookie", cookies);
                    }

                    int code = conn.getResponseCode();
                    for (Map.Entry<String, List<String>> entry : conn.getHeaderFields().entrySet()) {
                        if ("Set-Cookie".equalsIgnoreCase(entry.getKey()) && entry.getValue() != null) {
                            CookieManager cm = CookieManager.getInstance();
                            for (String sc : entry.getValue()) {
                                cm.setCookie(currentUrl.toString(), sc);
                            }
                        }
                    }

                    if (code == HttpURLConnection.HTTP_MOVED_PERM
                            || code == HttpURLConnection.HTTP_MOVED_TEMP
                            || code == HttpURLConnection.HTTP_SEE_OTHER
                            || code == 307
                            || code == 308) {
                        String locHeader = conn.getHeaderField("Location");
                        conn.disconnect();
                        conn = null;
                        if (locHeader == null || locHeader.isEmpty()) {
                            throw new IOException("HTTP " + code);
                        }
                        currentUrl = new URL(currentUrl, locHeader);
                        continue;
                    }
                    if (host.startsWith("accounts.google.")) {
                        throw new IOException("Auth required");
                    }
                    if (code < 200 || code >= 300) {
                        throw new IOException("HTTP " + code);
                    }
                    ready = true;
                    break;
                }
                if (!ready || conn == null) {
                    throw new IOException("Too many redirects");
                }

                try (InputStream in = conn.getInputStream();
                     OutputStream out = appCtx.getContentResolver().openOutputStream(targetUri, "w")) {
                    if (out == null) throw new IOException("Cannot open destination");
                    byte[] buf = new byte[16384];
                    int len;
                    while ((len = in.read(buf)) != -1) {
                        out.write(buf, 0, len);
                    }
                    out.flush();
                }
                String savedMsg = bgLoc.getString(R.string.toast_download_saved, pending.fileName());
                mainHandler.post(() -> Toast.makeText(appCtx, savedMsg, Toast.LENGTH_LONG).show());
            } catch (Throwable t) {
                Log.e(TAG, "Authenticated download failed", t);
                try {
                    DocumentsContract.deleteDocument(appCtx.getContentResolver(), targetUri);
                } catch (Throwable ignored) {
                }
                String err = t.getMessage() != null ? t.getMessage() : "network error";
                String failMsg = bgLoc.getString(R.string.toast_download_failed, err);
                mainHandler.post(() -> Toast.makeText(appCtx, failMsg, Toast.LENGTH_LONG).show());
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        });
    }

    private void enqueueFallbackDownloadManager(String url, String userAgent, String fileName, String mimetype) {
        try {
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            request.setMimeType(mimetype);
            String cookies = CookieManager.getInstance().getCookie(url);
            if (cookies != null && !cookies.isEmpty()) {
                request.addRequestHeader("Cookie", cookies);
            }
            if (userAgent != null && !userAgent.isEmpty()) {
                request.addRequestHeader("User-Agent", userAgent);
            }
            request.addRequestHeader("Referer", PersistentWebViewManager.GEMINI_URL);
            request.setTitle(fileName);
            request.setDescription("DrGemini");
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm != null) {
                dm.enqueue(request);
                Toast.makeText(this, loc().getString(R.string.toast_downloading, fileName), Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable t) {
            Log.e(TAG, "Fallback DownloadManager failed", t);
            Toast.makeText(this, loc().getString(R.string.toast_download_start_failed), Toast.LENGTH_SHORT).show();
        }
    }

    private String extractFileName(String url, @Nullable String contentDisposition, @Nullable String mimetype) {
        if (contentDisposition != null && !contentDisposition.isEmpty()) {
            Matcher mUtf8 = Pattern.compile("filename\\*\\s*=\\s*(?:[Uu][Tt][Ff]-8''|[^']*'')([^;\\r\\n]+)").matcher(contentDisposition);
            if (mUtf8.find()) {
                try {
                    String decoded = URLDecoder.decode(mUtf8.group(1).trim().replace("\"", ""), StandardCharsets.UTF_8.name());
                    if (!decoded.isEmpty()) return sanitizeDownloadName(decoded);
                } catch (Throwable ignored) {
                }
            }
            Matcher mPlain = Pattern.compile("filename\\s*=\\s*\"?([^\";\\r\\n]+)\"?", Pattern.CASE_INSENSITIVE).matcher(contentDisposition);
            if (mPlain.find()) {
                String raw = mPlain.group(1).trim();
                if (!raw.isEmpty()) return sanitizeDownloadName(raw);
            }
        }
        if (url.regionMatches(true, 0, "data:", 0, 5)) {
            return "";
        }
        String guessed = URLUtil.guessFileName(url, contentDisposition, mimetype);
        if (mimetype != null) {
            String cleanMime = mimetype.split(";")[0].trim().toLowerCase();
            if (("application/zip".equals(cleanMime) || "application/x-zip-compressed".equals(cleanMime))
                    && !guessed.toLowerCase().endsWith(".zip")) {
                int dot = guessed.lastIndexOf('.');
                guessed = (dot > 0 ? guessed.substring(0, dot) : guessed) + ".zip";
            }
        }
        return sanitizeDownloadName(guessed);
    }

    private String sanitizeDownloadName(@Nullable String name) {
        if (name == null || name.trim().isEmpty()) {
            return "gemini_download_" + System.currentTimeMillis();
        }
        return name.trim().replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    private String inferMimeType(@NonNull String fileName, @Nullable String mimetype) {
        String lower = fileName.toLowerCase();
        if (lower.endsWith(".zip")) return "application/zip";
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".csv")) return "text/csv";
        if (lower.endsWith(".json")) return "application/json";
        if (lower.endsWith(".txt") || lower.endsWith(".md")) return "text/plain";
        if (lower.endsWith(".mp4")) return "video/mp4";
        if (mimetype != null && !mimetype.trim().isEmpty()) {
            String clean = mimetype.split(";")[0].trim();
            if (!clean.isEmpty() && !"*/*".equals(clean)) return clean;
        }
        return "application/octet-stream";
    }

    private boolean isInAppHost(@Nullable String host) {
        if (host == null) return false;
        String lower = host.toLowerCase();
        if (lower.equals("play.google.com") || lower.equals("maps.google.com")) {
            return false;
        }
        return lower.equals("google.com")
                || lower.endsWith(".google.com")
                || lower.matches("^(?:[a-z0-9-]+\\.)*google\\.[a-z]{2,3}(?:\\.[a-z]{2})?$")
                || lower.equals("accounts.youtube.com")
                || lower.equals("googleusercontent.com")
                || lower.endsWith(".googleusercontent.com")
                || lower.equals("googleapis.com")
                || lower.endsWith(".googleapis.com")
                || lower.equals("gstatic.com")
                || lower.endsWith(".gstatic.com");
    }

    private void openExternalUrl(@NonNull Uri uri) {
        try {
            CustomTabsIntent customTabsIntent = new CustomTabsIntent.Builder()
                    .setShowTitle(true)
                    .build();
            customTabsIntent.launchUrl(this, uri);
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
            } catch (Throwable ignored) {
                Toast.makeText(this, loc().getString(R.string.toast_no_browser), Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void launchFileChooserInternal(@NonNull WebChromeClient.FileChooserParams params, boolean includeCamera) {
        try {
            Intent contentIntent = new Intent(Intent.ACTION_GET_CONTENT);
            contentIntent.addCategory(Intent.CATEGORY_OPENABLE);
            contentIntent.setType("*/*");

            String[] acceptTypes = params.getAcceptTypes();
            if (acceptTypes != null && acceptTypes.length > 0) {
                List<String> validMimes = new ArrayList<>();
                for (String type : acceptTypes) {
                    if (type != null && !type.trim().isEmpty()) {
                        validMimes.add(type.trim());
                    }
                }
                if (validMimes.size() == 1) {
                    contentIntent.setType(validMimes.get(0));
                } else if (validMimes.size() > 1) {
                    contentIntent.putExtra(Intent.EXTRA_MIME_TYPES, validMimes.toArray(new String[0]));
                }
            }

            if (params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
                contentIntent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            }

            List<Intent> extraIntents = new ArrayList<>();
            if (includeCamera && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                    == PackageManager.PERMISSION_GRANTED) {
                Intent cameraIntent = createCameraIntent();
                if (cameraIntent != null) {
                    extraIntents.add(cameraIntent);
                }
            }

            if (params.isCaptureEnabled() && !extraIntents.isEmpty()) {
                fileChooserLauncher.launch(extraIntents.get(0));
                return;
            }

            Intent chooser = Intent.createChooser(contentIntent, loc().getString(R.string.chooser_select_file));
            if (!extraIntents.isEmpty()) {
                chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, extraIntents.toArray(new Intent[0]));
            }
            fileChooserLauncher.launch(chooser);
        } catch (Throwable t) {
            Log.e(TAG, "File chooser launch failed", t);
            if (pendingFileCallback != null) {
                pendingFileCallback.onReceiveValue(null);
                pendingFileCallback = null;
            }
        }
    }

    private void pruneOldCameraCaptures(@NonNull File captureDir) {
        File[] files = captureDir.listFiles();
        if (files == null) return;
        long cutoff = System.currentTimeMillis() - CAPTURE_RETENTION_MS;
        for (File f : files) {
            if (f.isFile() && f.lastModified() < cutoff) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    @Nullable
    private Intent createCameraIntent() {
        try {
            File captureDir = new File(getCacheDir(), "captures");
            if (!captureDir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                captureDir.mkdirs();
            } else {
                pruneOldCameraCaptures(captureDir);
            }
            File photoFile = File.createTempFile("gemini_cam_", ".jpg", captureDir);
            Uri photoUri = FileProvider.getUriForFile(
                    this,
                    getPackageName() + ".fileprovider",
                    photoFile
            );
            pendingCameraOutputUri = photoUri;

            Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            intent.putExtra(MediaStore.EXTRA_OUTPUT, photoUri);
            intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            return intent;
        } catch (IOException e) {
            Log.w(TAG, "Cannot create temp capture file", e);
            pendingCameraOutputUri = null;
            return null;
        }
    }

    private void exitFullscreenVideo() {
        if (customFullscreenView != null) {
            binding.fullscreenContainer.removeView(customFullscreenView);
            binding.fullscreenContainer.setVisibility(View.GONE);
            customFullscreenView = null;
        }
        if (customViewCallback != null) {
            customViewCallback.onCustomViewHidden();
            customViewCallback = null;
        }
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        controller.show(WindowInsetsCompat.Type.systemBars());
    }

    private void dismissPopupDialog() {
        if (activePopupDialog != null) {
            Dialog d = activePopupDialog;
            activePopupDialog = null;
            if (d.isShowing()) {
                d.dismiss();
            }
        }
        if (activePopupWebView != null) {
            activePopupWebView.stopLoading();
            activePopupWebView.destroy();
            activePopupWebView = null;
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        sForegroundInstance = new WeakReference<>(this);
        KeepAliveService.setAppInForeground(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        sForegroundInstance = new WeakReference<>(this);
        KeepAliveService.setAppInForeground(true);
        if (webView != null) {
            webView.ensureActiveForBackground();
            webView.requestLayout();
            webView.invalidate();
        }
        ensureKeepAliveServiceRunning();
        updateEdgePillVisibility();
        deliverPendingSharedTextIfReady();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (webView != null && !exitingCleanly) {
            webView.ensureActiveForBackground();
        }
        try {
            CookieManager.getInstance().flush();
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (sForegroundInstance.get() == this) {
            sForegroundInstance = new WeakReference<>(null);
            KeepAliveService.setAppInForeground(false);
        }
        if (webView != null && !exitingCleanly) {
            webView.ensureActiveForBackground();
        }
    }

    @Override
    protected void onDestroy() {
        if (sForegroundInstance.get() == this) {
            sForegroundInstance = new WeakReference<>(null);
            KeepAliveService.setAppInForeground(false);
        }
        try {
            unregisterReceiver(serviceControlReceiver);
        } catch (Throwable ignored) {
        }
        dismissPopupDialog();

        if (activeControlDialog != null && activeControlDialog.isShowing()) {
            activeControlDialog.dismiss();
        }
        activeControlDialog = null;

        if (pendingFileCallback != null) {
            pendingFileCallback.onReceiveValue(null);
            pendingFileCallback = null;
        }
        pendingCameraChooserParams = null;

        if (pendingWebPermissionRequest != null) {
            try {
                pendingWebPermissionRequest.deny();
            } catch (Throwable ignored) {
            }
            pendingWebPermissionRequest = null;
        }

        if (exitingCleanly) {
            PersistentWebViewManager.getInstance().destroyPermanently();
        } else {
            PersistentWebViewManager.getInstance().detachForActivityDestroy(this);
        }
        if (!downloadExecutor.isShutdown()) {
            downloadExecutor.shutdown();
        }
        super.onDestroy();
    }

    private final class GeminiWebViewClient extends WebViewClient {

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            if (uri == null) return false;

            String scheme = uri.getScheme();
            if (scheme == null) return false;

            if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
                if (isInAppHost(uri.getHost())) {
                    return false;
                }
                openExternalUrl(uri);
                return true;
            }

            if ("intent".equalsIgnoreCase(scheme)) {
                try {
                    Intent parsed = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME);
                    String fallbackUrl = parsed.getStringExtra("browser_fallback_url");
                    if (fallbackUrl != null && !fallbackUrl.isEmpty()) {
                        Uri fbUri = Uri.parse(fallbackUrl);
                        if (isInAppHost(fbUri.getHost())) {
                            view.loadUrl(fallbackUrl);
                        } else {
                            openExternalUrl(fbUri);
                        }
                    } else if (parsed.getData() != null && isInAppHost(parsed.getData().getHost())) {
                        view.loadUrl(parsed.getData().toString());
                    } else {
                        startActivity(parsed);
                    }
                } catch (Throwable ignored) {
                }
                return true;
            }

            try {
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
            } catch (Throwable ignored) {
            }
            return true;
        }

        @Override
        public void onPageCommitVisible(WebView view, String url) {
            super.onPageCommitVisible(view, url);
            PersistentWebViewManager.getInstance().updateActiveMainFrameUrl(url);
            isFirstFrameCommitted = true;
        }

        @Override
        public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
            super.doUpdateVisitedHistory(view, url, isReload);
            PersistentWebViewManager.getInstance().updateActiveMainFrameUrl(url);
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            super.onPageStarted(view, url, favicon);
            PersistentWebViewManager.getInstance().updateActiveMainFrameUrl(url);
            binding.topProgressBar.setVisibility(View.VISIBLE);
            binding.topProgressBar.setProgress(15);

            // Injeksi idempoten selalu dijalankan sebagai pengaman ganda di build Release
            if (PersistentWebViewManager.isAllowedBridgeUrl(url)) {
                view.evaluateJavascript(SpoofScripts.VISIBILITY_SPOOF_AND_RAF_KEEPALIVE_JS, null);
                view.evaluateJavascript(SpoofScripts.setSpoofToggleJs(prefs.isSpoofVisibilityEnabled()), null);
            }
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            super.onPageFinished(view, url);
            PersistentWebViewManager.getInstance().updateActiveMainFrameUrl(url);
            isFirstFrameCommitted = true;
            binding.topProgressBar.setVisibility(View.GONE);
            if (PersistentWebViewManager.isAllowedBridgeUrl(url)) {
                view.evaluateJavascript(SpoofScripts.VISIBILITY_SPOOF_AND_RAF_KEEPALIVE_JS, null);
                view.evaluateJavascript(SpoofScripts.setSpoofToggleJs(prefs.isSpoofVisibilityEnabled()), null);
                deliverPendingSharedTextIfReady();
            }
            try {
                CookieManager.getInstance().flush();
            } catch (Throwable ignored) {
            }
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            Log.e(TAG, "WebView renderer process gone (didCrash=" + detail.didCrash() + "). Recovering.");
            String lastUrl = view != null ? view.getUrl() : PersistentWebViewManager.GEMINI_URL;
            webView = PersistentWebViewManager.getInstance().recreateAfterRendererCrash(
                    MainActivity.this,
                    binding.webviewContainer,
                    prefs,
                    lastUrl
            );
            bindWebViewClients(webView);
            Toast.makeText(MainActivity.this, loc().getString(R.string.toast_renderer_recovered), Toast.LENGTH_SHORT).show();
            return true;
        }
    }

    private final class GeminiWebChromeClient extends WebChromeClient {

        @Override
        public void onProgressChanged(WebView view, int newProgress) {
            super.onProgressChanged(view, newProgress);
            if (newProgress >= 100) {
                binding.topProgressBar.setVisibility(View.GONE);
            } else {
                binding.topProgressBar.setVisibility(View.VISIBLE);
                binding.topProgressBar.setProgress(Math.max(10, newProgress));
            }
        }

        @Override
        public boolean onShowFileChooser(
                WebView webView,
                ValueCallback<Uri[]> filePathCallback,
                FileChooserParams fileChooserParams
        ) {
            if (pendingFileCallback != null) {
                pendingFileCallback.onReceiveValue(null);
            }
            pendingFileCallback = filePathCallback;

            boolean hasCameraPerm = ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.CAMERA)
                    == PackageManager.PERMISSION_GRANTED;

            if (fileChooserParams.isCaptureEnabled() && !hasCameraPerm) {
                pendingCameraChooserParams = fileChooserParams;
                cameraCapturePermissionLauncher.launch(Manifest.permission.CAMERA);
                return true;
            }

            launchFileChooserInternal(fileChooserParams, hasCameraPerm);
            return true;
        }

        @Override
        public void onPermissionRequest(PermissionRequest request) {
            Uri origin = request.getOrigin();
            if (origin == null || origin.getHost() == null
                    || !origin.getHost().toLowerCase().endsWith(".google.com")) {
                request.deny();
                return;
            }

            List<String> neededAndroidPerms = new ArrayList<>();
            List<String> resources = Arrays.asList(request.getResources());

            if (resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                    && ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.RECORD_AUDIO)
                    != PackageManager.PERMISSION_GRANTED) {
                neededAndroidPerms.add(Manifest.permission.RECORD_AUDIO);
            }
            if (resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
                    && ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.CAMERA)
                    != PackageManager.PERMISSION_GRANTED) {
                neededAndroidPerms.add(Manifest.permission.CAMERA);
            }

            if (neededAndroidPerms.isEmpty()) {
                runOnUiThread(() -> request.grant(request.getResources()));
            } else {
                pendingWebPermissionRequest = request;
                webPermissionLauncher.launch(neededAndroidPerms.toArray(new String[0]));
            }
        }

        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            if (customFullscreenView != null) {
                callback.onCustomViewHidden();
                return;
            }
            customFullscreenView = view;
            customViewCallback = callback;
            binding.fullscreenContainer.addView(
                    view,
                    new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                    )
            );
            binding.fullscreenContainer.setVisibility(View.VISIBLE);
            WindowInsetsControllerCompat controller =
                    WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
            controller.hide(WindowInsetsCompat.Type.systemBars());
            controller.setSystemBarsBehavior(
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            );
        }

        @Override
        public void onHideCustomView() {
            exitFullscreenVideo();
        }

        @SuppressLint("SetJavaScriptEnabled")
        @Override
        public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
            WebView.HitTestResult hit = view.getHitTestResult();
            if (hit != null && hit.getExtra() != null && hit.getExtra().startsWith("http")) {
                Uri hitUri = Uri.parse(hit.getExtra());
                if (!isInAppHost(hitUri.getHost())) {
                    openExternalUrl(hitUri);
                    return false;
                }
            }

            dismissPopupDialog();

            WebView popupWebView = new WebView(MainActivity.this);
            WebSettings s = popupWebView.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setJavaScriptCanOpenWindowsAutomatically(true);
            s.setSupportMultipleWindows(true);
            UserAgentHelper.applyBrowserIdentity(getApplicationContext(), s, prefs.isDesktopModeEnabled());

            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            cm.setAcceptThirdPartyCookies(popupWebView, true);

            popupWebView.setBackgroundColor(ContextCompat.getColor(MainActivity.this, R.color.surface_bg));
            popupWebView.setAlpha(0f);
            Dialog popupDialog = new Dialog(MainActivity.this, android.R.style.Theme_Translucent_NoTitleBar);
            popupDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            popupDialog.setContentView(popupWebView, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
            ));
            popupDialog.setOnDismissListener(d -> {
                if (activePopupWebView != null) {
                    activePopupWebView.stopLoading();
                    activePopupWebView.destroy();
                    activePopupWebView = null;
                }
                activePopupDialog = null;
            });

            popupWebView.setDownloadListener((url, ua, cd, mime, len) -> {
                String popupUrl = popupWebView.getUrl();
                dismissPopupDialog();
                handleDownload(popupWebView, popupUrl, url, ua, cd, mime);
            });

            popupWebView.setWebViewClient(new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView pv, WebResourceRequest req) {
                    Uri u = req.getUrl();
                    if (u != null && ("http".equalsIgnoreCase(u.getScheme()) || "https".equalsIgnoreCase(u.getScheme()))) {
                        if (!isInAppHost(u.getHost())) {
                            dismissPopupDialog();
                            openExternalUrl(u);
                            return true;
                        }
                    }
                    return false;
                }

                @Override
                public void onPageCommitVisible(WebView pv, String url) {
                    super.onPageCommitVisible(pv, url);
                    pv.setAlpha(1f);
                }
            });

            popupWebView.setWebChromeClient(new WebChromeClient() {
                @Override
                public void onCloseWindow(WebView window) {
                    dismissPopupDialog();
                }
            });

            activePopupWebView = popupWebView;
            activePopupDialog = popupDialog;
            popupDialog.show();

            WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
            transport.setWebView(popupWebView);
            resultMsg.sendToTarget();
            return true;
        }
    }
}
