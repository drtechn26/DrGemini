package com.drtechn.drgemini.bridge;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.widget.Toast;

import com.drtechn.drgemini.R;
import com.drtechn.drgemini.config.LocaleHelper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DrGeminiBridge {

    private static final String TAG = "DrGeminiBridge";
    private final Context appContext;
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public DrGeminiBridge(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public void shutdown() {
        if (!ioExecutor.isShutdown()) {
            ioExecutor.shutdown();
        }
    }

    @JavascriptInterface
    public void saveBase64File(String dataUrl, String suggestedName, String mimeType) {
        if (dataUrl == null || dataUrl.isEmpty() || ioExecutor.isShutdown()) return;

        ioExecutor.execute(() -> {
            Context loc = LocaleHelper.wrap(appContext);
            try {
                String resolvedMime = (mimeType != null && !mimeType.isEmpty())
                        ? mimeType
                        : "application/octet-stream";
                String base64Payload = dataUrl;

                int commaIndex = dataUrl.indexOf(',');
                if (commaIndex > 0) {
                    String header = dataUrl.substring(0, commaIndex);
                    if (header.startsWith("data:") && header.contains(";")) {
                        String extracted = header.substring(5, header.indexOf(';'));
                        if (!extracted.isEmpty()) {
                            resolvedMime = extracted;
                        }
                    }
                    base64Payload = dataUrl.substring(commaIndex + 1);
                }

                byte[] bytes = Base64.decode(base64Payload, Base64.DEFAULT);
                String safeName = sanitizeFileName(suggestedName, resolvedMime);

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
                    values.put(MediaStore.Downloads.MIME_TYPE, resolvedMime);
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/DrGemini");

                    ContentResolver resolver = appContext.getContentResolver();
                    Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri != null) {
                        try (OutputStream out = resolver.openOutputStream(uri)) {
                            if (out != null) {
                                out.write(bytes);
                                out.flush();
                            }
                        }
                        showToast(loc.getString(R.string.toast_saved_downloads_dir, safeName));
                    }
                } else {
                    File publicDir = new File(
                            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                            "DrGemini"
                    );
                    File targetDir = (publicDir.exists() || publicDir.mkdirs())
                            ? publicDir
                            : appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                    if (targetDir != null) {
                        File outFile = new File(targetDir, safeName);
                        try (FileOutputStream fos = new FileOutputStream(outFile)) {
                            fos.write(bytes);
                            fos.flush();
                        }
                        showToast(loc.getString(R.string.toast_download_saved, outFile.getName()));
                    }
                }
            } catch (Throwable t) {
                Log.e(TAG, "Failed saving downloaded file", t);
                showToast(loc.getString(R.string.toast_save_failed));
            }
        });
    }

    private String sanitizeFileName(String raw, String mime) {
        String name = (raw == null || raw.trim().isEmpty())
                ? "gemini_" + System.currentTimeMillis()
                : raw.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (!name.contains(".")) {
            if (mime.contains("png")) name += ".png";
            else if (mime.contains("jpeg") || mime.contains("jpg")) name += ".jpg";
            else if (mime.contains("webp")) name += ".webp";
            else if (mime.contains("pdf")) name += ".pdf";
            else if (mime.contains("csv")) name += ".csv";
            else if (mime.contains("json")) name += ".json";
            else if (mime.contains("text")) name += ".txt";
        }
        return name;
    }

    private void showToast(String message) {
        mainHandler.post(() -> Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show());
    }
}
