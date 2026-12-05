package com.drtechn.drgemini.webview;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.webkit.WebView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

public class PersistentWebView extends WebView {

    private volatile boolean spoofVisibleInBackground = true;
    private volatile boolean tearingDown = false;

    public PersistentWebView(@NonNull Context context) {
        super(context);
    }

    public PersistentWebView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public PersistentWebView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public void setSpoofVisibleInBackground(boolean enabled) {
        this.spoofVisibleInBackground = enabled;
        if (enabled && !tearingDown) {
            super.onWindowVisibilityChanged(View.VISIBLE);
            ensureActiveForBackground();
        }
    }

    public boolean isSpoofVisibleInBackground() {
        return spoofVisibleInBackground;
    }

    public void markTearingDown() {
        this.tearingDown = true;
    }

    public void ensureActiveForBackground() {
        if (!tearingDown) {
            try {
                onResume();
                resumeTimers();
                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
            } catch (Throwable ignored) {
            }
        }
    }

    public void pulseBackgroundHeartbeat() {
        if (tearingDown) return;
        ensureActiveForBackground();
        if (spoofVisibleInBackground) {
            try {
                super.onWindowVisibilityChanged(View.VISIBLE);
                evaluateJavascript("window.__drGeminiNativeTick && window.__drGeminiNativeTick();", null);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void dispatchWindowVisibilityChanged(int visibility) {
        if (spoofVisibleInBackground && !tearingDown && visibility != View.VISIBLE) {
            super.dispatchWindowVisibilityChanged(View.VISIBLE);
            return;
        }
        super.dispatchWindowVisibilityChanged(visibility);
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        if (spoofVisibleInBackground && !tearingDown && visibility != View.VISIBLE) {
            super.onWindowVisibilityChanged(View.VISIBLE);
            return;
        }
        super.onWindowVisibilityChanged(visibility);
    }

    @Override
    protected void onVisibilityChanged(@NonNull View changedView, int visibility) {
        if (spoofVisibleInBackground && !tearingDown && visibility != View.VISIBLE) {
            super.onVisibilityChanged(changedView, View.VISIBLE);
            return;
        }
        super.onVisibilityChanged(changedView, visibility);
    }

    @Override
    public void onVisibilityAggregated(boolean isVisible) {
        if (spoofVisibleInBackground && !tearingDown && !isVisible) {
            super.onVisibilityAggregated(true);
            return;
        }
        super.onVisibilityAggregated(isVisible);
    }

    @Override
    public int getWindowVisibility() {
        if (spoofVisibleInBackground && !tearingDown && isAttachedToWindow()) {
            return View.VISIBLE;
        }
        return super.getWindowVisibility();
    }
}
