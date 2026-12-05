package com.drtechn.drgemini.config;

import android.content.Context;
import android.content.SharedPreferences;

public final class PrefManager {

    private static final String PREFS_NAME = "drgemini_prefs";
    private static final String KEY_KEEP_ALIVE = "keep_alive_enabled";
    private static final String KEY_SPOOF_VISIBILITY = "spoof_visibility_enabled";
    private static final String KEY_DESKTOP_MODE = "desktop_mode_enabled";
    private static final String KEY_KEEP_SCREEN_ON = "keep_screen_on";
    private static final String KEY_SHOW_EDGE_PILL = "show_edge_pill";
    private static final String KEY_PILL_Y_RATIO = "pill_y_ratio";
    private static final String KEY_APP_LANGUAGE = "app_language";

    private final SharedPreferences prefs;

    public PrefManager(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public boolean isKeepAliveEnabled() {
        return prefs.getBoolean(KEY_KEEP_ALIVE, true);
    }

    public void setKeepAliveEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_KEEP_ALIVE, enabled).apply();
    }

    public boolean isSpoofVisibilityEnabled() {
        return prefs.getBoolean(KEY_SPOOF_VISIBILITY, true);
    }

    public void setSpoofVisibilityEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_SPOOF_VISIBILITY, enabled).apply();
    }

    public boolean isDesktopModeEnabled() {
        return prefs.getBoolean(KEY_DESKTOP_MODE, false);
    }

    public void setDesktopModeEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_DESKTOP_MODE, enabled).apply();
    }

    public boolean isKeepScreenOn() {
        return prefs.getBoolean(KEY_KEEP_SCREEN_ON, false);
    }

    public void setKeepScreenOn(boolean enabled) {
        prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON, enabled).apply();
    }

    public boolean isShowEdgePill() {
        return prefs.getBoolean(KEY_SHOW_EDGE_PILL, true);
    }

    public void setShowEdgePill(boolean show) {
        prefs.edit().putBoolean(KEY_SHOW_EDGE_PILL, show).apply();
    }

    public float getPillYRatio() {
        return prefs.getFloat(KEY_PILL_Y_RATIO, 0.45f);
    }

    public void setPillYRatio(float ratio) {
        float clamped = Math.max(0.12f, Math.min(0.85f, ratio));
        prefs.edit().putFloat(KEY_PILL_Y_RATIO, clamped).apply();
    }

    public String getAppLanguage() {
        return prefs.getString(KEY_APP_LANGUAGE, LocaleHelper.LANG_EN);
    }

    public void setAppLanguage(String languageCode) {
        String normalized = LocaleHelper.LANG_ID.equalsIgnoreCase(languageCode)
                ? LocaleHelper.LANG_ID
                : LocaleHelper.LANG_EN;
        prefs.edit().putString(KEY_APP_LANGUAGE, normalized).apply();
    }
}
