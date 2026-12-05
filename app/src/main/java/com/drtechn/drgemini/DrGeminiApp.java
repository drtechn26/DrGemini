package com.drtechn.drgemini;

import android.app.Application;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewOutcomeReceiver;
import androidx.webkit.WebViewStartUpConfig;
import androidx.webkit.WebViewStartUpResult;
import androidx.webkit.WebViewStartupException;
import com.drtechn.drgemini.service.KeepAliveService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class DrGeminiApp extends Application {

    private static final String TAG = "DrGeminiApp";
    private static volatile boolean sWebViewWarmUpFinished = false;
    private ExecutorService startupExecutor;

    @Override
    public void onCreate() {
        super.onCreate();
        KeepAliveService.ensureNotificationChannel(this);
        warmUpWebViewAsync();
    }

    private void warmUpWebViewAsync() {
        startupExecutor = Executors.newSingleThreadExecutor();
        try {
            WebViewStartUpConfig startUpConfig = new WebViewStartUpConfig.Builder(startupExecutor)
                    .build();

            WebViewCompat.startUpWebView(
                    this,
                    startUpConfig,
                    new WebViewOutcomeReceiver<WebViewStartUpResult, WebViewStartupException>() {
                        @Override
                        public void onResult(@NonNull WebViewStartUpResult result) {
                            sWebViewWarmUpFinished = true;
                            Log.d(TAG, "Async WebView startup completed.");
                            shutdownStartupExecutor();
                        }

                        @Override
                        public void onError(@NonNull WebViewStartupException error) {
                            Log.w(TAG, "Async WebView startup reported error, continuing fallback.", error);
                            shutdownStartupExecutor();
                        }
                    }
            );
        } catch (Throwable t) {
            Log.w(TAG, "WebViewCompat.startUpWebView unavailable on this device.", t);
            shutdownStartupExecutor();
        }
    }

    private void shutdownStartupExecutor() {
        if (startupExecutor != null && !startupExecutor.isShutdown()) {
            startupExecutor.shutdown();
        }
    }

    public static boolean isWebViewWarmUpFinished() {
        return sWebViewWarmUpFinished;
    }
}
