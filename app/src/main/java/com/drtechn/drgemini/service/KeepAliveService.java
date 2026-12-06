package com.drtechn.drgemini.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import com.drtechn.drgemini.MainActivity;
import com.drtechn.drgemini.R;
import com.drtechn.drgemini.config.LocaleHelper;
import com.drtechn.drgemini.config.PrefManager;
import com.drtechn.drgemini.webview.PersistentWebView;
import com.drtechn.drgemini.webview.PersistentWebViewManager;

public class KeepAliveService extends Service {

    private static final String TAG = "KeepAliveService";
    public static final String CHANNEL_ID = "drgemini_keep_alive_channel";
    public static final int NOTIFICATION_ID = 20261;

    private static final long HEARTBEAT_INTERVAL_MS = 4000L;
    private static final long WAKELOCK_LEASE_MS = 10L * 60L * 1000L;
    private static final long WAKELOCK_RENEW_MS = 4L * 60L * 1000L;

    public static final String ACTION_START = "com.drtechn.drgemini.action.START";
    public static final String ACTION_STOP = "com.drtechn.drgemini.action.STOP";
    public static final String ACTION_EXIT_ALL = "com.drtechn.drgemini.action.EXIT_ALL";
    public static final String ACTION_REFRESH_LANGUAGE = "com.drtechn.drgemini.action.REFRESH_LANGUAGE";

    public static final String BROADCAST_EXIT_APP = "com.drtechn.drgemini.broadcast.EXIT_APP";
    public static final String EXTRA_SHOW_PILL = "com.drtechn.drgemini.extra.SHOW_PILL";

    private static volatile boolean sRunning = false;
    private static volatile boolean sAppInForeground = false;
    private static volatile KeepAliveService sActiveService;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private volatile boolean isOnline = true;
    private long lastWakeLockRenewElapsedMs = 0L;

    private final Runnable heartbeatRunnable = new Runnable() {
        @Override
        public void run() {
            if (!sRunning || sAppInForeground || sActiveService != KeepAliveService.this) {
                return;
            }
            acquireLocks(false);
            PersistentWebView wv = PersistentWebViewManager.getInstance().getWebView();
            if (wv != null) {
                wv.pulseBackgroundHeartbeat();
            }
            mainHandler.postDelayed(this, HEARTBEAT_INTERVAL_MS);
        }
    };

    public static boolean isRunning() {
        return sRunning;
    }

    public static boolean isWakeLockHeld() {
        KeepAliveService svc = sActiveService;
        PowerManager.WakeLock wl = svc != null ? svc.wakeLock : null;
        return wl != null && wl.isHeld();
    }

    public static void setAppInForeground(boolean inForeground) {
        sAppInForeground = inForeground;
        KeepAliveService svc = sActiveService;
        if (svc != null) {
            svc.syncHeartbeatSchedule(true);
        }
    }

    public static void ensureNotificationChannel(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;

        Context loc = LocaleHelper.wrap(context);
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                loc.getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
        );
        channel.setDescription(loc.getString(R.string.notif_channel_desc));
        channel.setShowBadge(false);
        channel.setSound(null, null);
        manager.createNotificationChannel(channel);
    }

    public static boolean start(Context context) {
        Intent intent = new Intent(context, KeepAliveService.class);
        intent.setAction(ACTION_START);
        try {
            ContextCompat.startForegroundService(context, intent);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "Unable to start foreground service right now.", t);
            return false;
        }
    }

    public static void stop(Context context) {
        Intent intent = new Intent(context, KeepAliveService.class);
        intent.setAction(ACTION_STOP);
        try {
            context.startService(intent);
        } catch (Throwable t) {
            context.stopService(new Intent(context, KeepAliveService.class));
        }
    }

    public static void refreshLanguage(Context context) {
        ensureNotificationChannel(context);
        if (!sRunning) return;
        Intent intent = new Intent(context, KeepAliveService.class);
        intent.setAction(ACTION_REFRESH_LANGUAGE);
        try {
            context.startService(intent);
        } catch (Throwable t) {
            Log.w(TAG, "Unable to refresh notification language.", t);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sActiveService = this;
        ensureNotificationChannel(this);
        connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        registerNetworkMonitor();
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        if (intent == null && !new PrefManager(this).isKeepAliveEnabled()) {
            stopServiceCleanly(false, startId);
            return START_NOT_STICKY;
        }

        String action = intent != null ? intent.getAction() : ACTION_START;

        if (ACTION_STOP.equals(action)) {
            stopServiceCleanly(false, startId);
            return START_NOT_STICKY;
        }

        if (ACTION_EXIT_ALL.equals(action)) {
            stopServiceCleanly(true, -1);
            return START_NOT_STICKY;
        }

        if (ACTION_REFRESH_LANGUAGE.equals(action)) {
            ensureNotificationChannel(this);
            if (sRunning) {
                updateNotification();
                return START_STICKY;
            }
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        if (!startInForeground()) {
            sRunning = false;
            mainHandler.removeCallbacksAndMessages(null);
            releaseLocks();
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        if (networkCallback == null) {
            registerNetworkMonitor();
        }
        sRunning = true;
        acquireLocks(true);
        syncHeartbeatSchedule(false);
        return START_STICKY;
    }

    private void syncHeartbeatSchedule(boolean forceLockRenew) {
        mainHandler.post(() -> {
            mainHandler.removeCallbacks(heartbeatRunnable);
            if (sActiveService == KeepAliveService.this && sRunning && !sAppInForeground) {
                acquireLocks(forceLockRenew);
                mainHandler.postDelayed(heartbeatRunnable, HEARTBEAT_INTERVAL_MS);
            }
        });
    }

    private boolean startInForeground() {
        Notification notification = buildNotification();
        int fgsType = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "Failed to enter foreground state.", t);
            return false;
        }
    }

    private Notification buildNotification() {
        Context loc = LocaleHelper.wrap(this);

        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        PendingIntent openPending = PendingIntent.getActivity(
                this,
                100,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Intent showPillIntent = new Intent(this, MainActivity.class);
        showPillIntent.putExtra(EXTRA_SHOW_PILL, true);
        showPillIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        PendingIntent showPillPending = PendingIntent.getActivity(
                this,
                101,
                showPillIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Intent exitIntent = new Intent(this, KeepAliveService.class);
        exitIntent.setAction(ACTION_EXIT_ALL);
        PendingIntent exitPending = PendingIntent.getService(
                this,
                102,
                exitIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        String contentText = isOnline
                ? loc.getString(R.string.notif_text_online)
                : loc.getString(R.string.notif_text_offline);

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_gemini)
                .setContentTitle(loc.getString(R.string.notif_title))
                .setContentText(contentText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setContentIntent(openPending)
                .addAction(0, loc.getString(R.string.notif_action_show_menu), showPillPending)
                .addAction(0, loc.getString(R.string.notif_action_exit), exitPending)
                .build();
    }

    private void updateNotification() {
        if (!sRunning) return;
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.notify(NOTIFICATION_ID, buildNotification());
        }
    }

    @SuppressWarnings("deprecation")
    private void acquireLocks(boolean forceRenew) {
        long now = SystemClock.elapsedRealtime();
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DrGemini:BackgroundStreamLock");
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null && (forceRenew || !wakeLock.isHeld() || (now - lastWakeLockRenewElapsedMs) >= WAKELOCK_RENEW_MS)) {
                wakeLock.acquire(WAKELOCK_LEASE_MS);
                lastWakeLockRenewElapsedMs = now;
            }
        } catch (Throwable t) {
            Log.w(TAG, "Unable to acquire WakeLock", t);
        }

        try {
            if (wifiLock == null) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    int mode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                            ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                            : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                    wifiLock = wm.createWifiLock(mode, "DrGemini:BackgroundWifiLock");
                    wifiLock.setReferenceCounted(false);
                }
            }
            if (wifiLock != null && !wifiLock.isHeld()) {
                wifiLock.acquire();
            }
        } catch (Throwable t) {
            Log.w(TAG, "Unable to acquire WifiLock", t);
        }
    }

    private void releaseLocks() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Throwable ignored) {
        }
        try {
            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
            }
        } catch (Throwable ignored) {
        }
    }

    private void registerNetworkMonitor() {
        if (connectivityManager == null) return;
        try {
            NetworkRequest request = new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build();

            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(@NonNull Network network) {
                    isOnline = true;
                    updateNotification();
                    PersistentWebView wv = PersistentWebViewManager.getInstance().getWebView();
                    if (wv != null) {
                        wv.post(wv::pulseBackgroundHeartbeat);
                    }
                }

                @Override
                public void onLost(@NonNull Network network) {
                    isOnline = false;
                    updateNotification();
                }
            };
            connectivityManager.registerNetworkCallback(request, networkCallback);
        } catch (Throwable t) {
            Log.w(TAG, "Unable to register NetworkCallback", t);
        }
    }

    private void unregisterNetworkMonitor() {
        if (connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (Throwable ignored) {
            }
            networkCallback = null;
        }
    }

    private void stopServiceCleanly(boolean exitWholeApp, int startId) {
        sRunning = false;
        mainHandler.removeCallbacksAndMessages(null);
        releaseLocks();
        unregisterNetworkMonitor();
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);

        if (exitWholeApp) {
            Intent exitBroadcast = new Intent(BROADCAST_EXIT_APP);
            exitBroadcast.setPackage(getPackageName());
            sendBroadcast(exitBroadcast);
            PersistentWebViewManager.getInstance().destroyPermanently();
        }
        if (startId > 0) {
            stopSelf(startId);
        } else {
            stopSelf();
        }
    }

    @Override
    public void onDestroy() {
        sRunning = false;
        if (sActiveService == this) {
            sActiveService = null;
        }
        mainHandler.removeCallbacksAndMessages(null);
        releaseLocks();
        unregisterNetworkMonitor();
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
