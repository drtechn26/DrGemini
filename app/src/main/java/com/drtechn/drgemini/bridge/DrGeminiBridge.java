package com.drtechn.drgemini.bridge;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.drtechn.drgemini.R;
import com.drtechn.drgemini.config.LocaleHelper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.SecureRandom;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public final class DrGeminiBridge {

    private static final String TAG = "DrGeminiBridge";
    private static final int IO_BUFFER_SIZE = 16 * 1024;
    private static final int TEXT_DECODE_BUFFER_SIZE = 8 * 1024;
    private static final int MAX_DATA_URL_HEADER_LENGTH = 4096;
    private static final int MAX_FILENAME_LENGTH = 120;
    static final long MAX_DOWNLOAD_BYTES = 512L * 1024L * 1024L;
    private static final long SESSION_TTL_MS = 2L * 60L * 1000L;
    private static final int MAX_PENDING_TOKENS = 16;
    private static final int MAX_ACTIVE_TRANSFERS = 4;
    private static final int TOKEN_HEX_LENGTH = 32;

    private final Context appContext;
    private final BooleanSupplier originAllowedSupplier;
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final SecureRandom secureRandom = new SecureRandom();

    private final ConcurrentHashMap<String, PendingAuthorization> pendingTokens = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ActiveTransfer> activeTransfers = new ConcurrentHashMap<>();

    private record PendingAuthorization(
            @Nullable String suggestedName,
            @Nullable String mimeType,
            long createdElapsedMs
    ) {
    }

    private static final class ActiveTransfer {
        final DownloadSink sink;
        final byte[] ioBuffer = new byte[IO_BUFFER_SIZE];
        long bytesWritten = 0L;
        volatile long lastTouchElapsedMs;

        ActiveTransfer(DownloadSink sink, long nowElapsedMs) {
            this.sink = sink;
            this.lastTouchElapsedMs = nowElapsedMs;
        }

        void touch(long nowElapsedMs) {
            this.lastTouchElapsedMs = nowElapsedMs;
        }
    }

    private interface DownloadSink {
        @NonNull
        OutputStream outputStream();

        @NonNull
        String commit(@NonNull Context localizedContext) throws IOException;

        void abort();
    }

    public DrGeminiBridge(@NonNull Context context, @NonNull BooleanSupplier originAllowedSupplier) {
        this.appContext = context.getApplicationContext();
        this.originAllowedSupplier = originAllowedSupplier;
    }

    public void shutdown() {
        pendingTokens.clear();
        if (!ioExecutor.isShutdown()) {
            try {
                ioExecutor.execute(this::abortAllActiveTransfersOnIoThread);
            } catch (Throwable ignored) {
            }
            ioExecutor.shutdown();
        }
    }

    @Nullable
    public String issueDownloadToken(@Nullable String suggestedName, @Nullable String mimeType) {
        if (ioExecutor.isShutdown() || !originAllowedSupplier.getAsBoolean()) {
            return null;
        }
        long now = SystemClock.elapsedRealtime();
        prunePendingTokens(now);

        if (pendingTokens.size() >= MAX_PENDING_TOKENS) {
            String oldestKey = null;
            long oldestTime = Long.MAX_VALUE;
            for (Map.Entry<String, PendingAuthorization> entry : pendingTokens.entrySet()) {
                if (entry.getValue().createdElapsedMs() < oldestTime) {
                    oldestTime = entry.getValue().createdElapsedMs();
                    oldestKey = entry.getKey();
                }
            }
            if (oldestKey != null) {
                pendingTokens.remove(oldestKey);
            }
        }

        byte[] randomBytes = new byte[TOKEN_HEX_LENGTH / 2];
        secureRandom.nextBytes(randomBytes);
        StringBuilder sb = new StringBuilder(TOKEN_HEX_LENGTH);
        for (byte b : randomBytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        String token = sb.toString();
        pendingTokens.put(token, new PendingAuthorization(suggestedName, mimeType, now));
        return token;
    }

    public boolean saveDataUrl(@Nullable String dataUrl, @Nullable String suggestedName, @Nullable String mimeType) {
        if (dataUrl == null || dataUrl.isEmpty() || ioExecutor.isShutdown() || !originAllowedSupplier.getAsBoolean()) {
            return false;
        }
        if (!dataUrl.regionMatches(true, 0, "data:", 0, 5)) {
            return false;
        }
        try {
            ioExecutor.execute(() -> saveDataUrlOnIoThread(dataUrl, suggestedName, mimeType));
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "Unable to schedule data URL save", t);
            return false;
        }
    }

    public void handleWebMessage(@Nullable String rawMessage, @NonNull Consumer<String> replySender) {
        if (rawMessage == null || rawMessage.isEmpty() || ioExecutor.isShutdown()) {
            return;
        }

        int firstNl = rawMessage.indexOf('\n');
        if (firstNl <= 0) {
            return;
        }
        String cmd = rawMessage.substring(0, firstNl);
        int secondNl = rawMessage.indexOf('\n', firstNl + 1);

        try {
            dispatchWebMessage(cmd, rawMessage, firstNl, secondNl, replySender);
        } catch (RejectedExecutionException e) {
            Log.w(TAG, "Bridge executor already shut down; dropping WebMessage", e);
        }
    }

    private void dispatchWebMessage(
            @NonNull String cmd,
            @NonNull String rawMessage,
            int firstNl,
            int secondNl,
            @NonNull Consumer<String> replySender
    ) {
        switch (cmd) {
            case "BEGIN" -> {
                if (secondNl <= firstNl + 1) return;
                String token = rawMessage.substring(firstNl + 1, secondNl).trim();
                if (!isValidTokenFormat(token)) return;
                int thirdNl = rawMessage.indexOf('\n', secondNl + 1);
                String sizePart = thirdNl < 0
                        ? rawMessage.substring(secondNl + 1).trim()
                        : rawMessage.substring(secondNl + 1, thirdNl).trim();
                String blobMime = thirdNl < 0 ? "" : rawMessage.substring(thirdNl + 1).trim();
                long totalBytes;
                try {
                    totalBytes = Long.parseLong(sizePart);
                } catch (NumberFormatException e) {
                    sendReply(replySender, token, "ERR");
                    return;
                }
                ioExecutor.execute(() -> {
                    boolean ok = beginTransferOnIoThread(token, totalBytes, blobMime);
                    sendReply(replySender, token, ok ? "OK" : "ERR");
                });
            }
            case "CHUNK" -> {
                if (secondNl <= firstNl + 1) return;
                String token = rawMessage.substring(firstNl + 1, secondNl).trim();
                if (!isValidTokenFormat(token)) return;
                int payloadStart = secondNl + 1;
                ioExecutor.execute(() -> {
                    boolean ok = appendChunkOnIoThread(token, rawMessage, payloadStart, rawMessage.length());
                    sendReply(replySender, token, ok ? "OK" : "ERR");
                });
            }
            case "FINISH" -> {
                String token = (secondNl < 0
                        ? rawMessage.substring(firstNl + 1)
                        : rawMessage.substring(firstNl + 1, secondNl)).trim();
                if (!isValidTokenFormat(token)) return;
                ioExecutor.execute(() -> {
                    boolean ok = finishTransferOnIoThread(token);
                    sendReply(replySender, token, ok ? "DONE" : "ERR");
                });
            }
            case "ABORT" -> {
                String token = (secondNl < 0
                        ? rawMessage.substring(firstNl + 1)
                        : rawMessage.substring(firstNl + 1, secondNl)).trim();
                if (!isValidTokenFormat(token)) return;
                ioExecutor.execute(() -> {
                    abortTransferOnIoThread(token);
                    sendReply(replySender, token, "ABORTED");
                });
            }
            default -> {
            }
        }
    }

    @JavascriptInterface
    public boolean beginBlobSave(String token, String totalBytesStr, String blobMime) {
        if (!isValidTokenFormat(token) || ioExecutor.isShutdown() || !originAllowedSupplier.getAsBoolean()) {
            return false;
        }
        long totalBytes;
        try {
            totalBytes = totalBytesStr != null ? Long.parseLong(totalBytesStr.trim()) : -1L;
        } catch (NumberFormatException e) {
            return false;
        }
        return runOnIoThreadBlocking(() -> beginTransferOnIoThread(token, totalBytes, blobMime));
    }

    @JavascriptInterface
    public boolean appendBlobChunk(String token, String chunkData) {
        if (!isValidTokenFormat(token)
                || chunkData == null
                || ioExecutor.isShutdown()
                || !originAllowedSupplier.getAsBoolean()) {
            return false;
        }
        return runOnIoThreadBlocking(() -> appendChunkOnIoThread(token, chunkData, 0, chunkData.length()));
    }

    @JavascriptInterface
    public boolean finishBlobSave(String token) {
        if (!isValidTokenFormat(token) || ioExecutor.isShutdown() || !originAllowedSupplier.getAsBoolean()) {
            return false;
        }
        return runOnIoThreadBlocking(() -> finishTransferOnIoThread(token));
    }

    @JavascriptInterface
    public void abortBlobSave(String token) {
        if (!isValidTokenFormat(token) || ioExecutor.isShutdown()) {
            return;
        }
        try {
            ioExecutor.execute(() -> abortTransferOnIoThread(token));
        } catch (Throwable ignored) {
        }
    }

    private boolean runOnIoThreadBlocking(@NonNull java.util.concurrent.Callable<Boolean> task) {
        try {
            Future<Boolean> future = ioExecutor.submit(task);
            return Boolean.TRUE.equals(future.get(30L, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Log.w(TAG, "Bridge I/O operation interrupted", e);
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "Bridge I/O operation failed", t);
            return false;
        }
    }

    private boolean beginTransferOnIoThread(@NonNull String token, long totalBytes, @Nullable String blobMime) {
        long now = SystemClock.elapsedRealtime();
        prunePendingTokens(now);
        pruneStaleTransfersOnIoThread(now);

        PendingAuthorization auth = pendingTokens.remove(token);
        if (auth == null || (now - auth.createdElapsedMs()) > SESSION_TTL_MS) {
            return false;
        }
        if (!originAllowedSupplier.getAsBoolean()) {
            return false;
        }
        if (totalBytes < 0L || totalBytes > MAX_DOWNLOAD_BYTES || activeTransfers.size() >= MAX_ACTIVE_TRANSFERS) {
            showSaveFailedToast();
            return false;
        }

        String resolvedMime = resolveBlobMime(auth.mimeType(), blobMime);
        String safeName = sanitizeFileName(auth.suggestedName(), resolvedMime);
        DownloadSink sink = null;
        try {
            sink = openDownloadSink(safeName, resolvedMime);
            activeTransfers.put(token, new ActiveTransfer(sink, now));
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "Failed opening download sink", t);
            if (sink != null) {
                sink.abort();
            }
            showSaveFailedToast();
            return false;
        }
    }

    private boolean appendChunkOnIoThread(
            @NonNull String token,
            @NonNull CharSequence source,
            int offset,
            int end
    ) {
        ActiveTransfer transfer = activeTransfers.get(token);
        if (transfer == null) {
            return false;
        }
        if (!originAllowedSupplier.getAsBoolean()) {
            activeTransfers.remove(token);
            transfer.sink.abort();
            showSaveFailedToast();
            return false;
        }

        try {
            int payloadStart = offset;
            if ((end - offset) >= 5 && CharSequenceUtil.regionMatchesIgnoreCase(source, offset, "data:", 5)) {
                int headerLimit = Math.min(end, offset + MAX_DATA_URL_HEADER_LENGTH);
                int comma = CharSequenceUtil.indexOf(source, ',', offset + 5, headerLimit);
                if (comma < 0) {
                    throw new IOException("Missing comma in data URL chunk");
                }
                payloadStart = comma + 1;
            }

            long remainingBudget = MAX_DOWNLOAD_BYTES - transfer.bytesWritten;
            long written = streamBase64ToOutput(
                    source,
                    payloadStart,
                    end,
                    transfer.sink.outputStream(),
                    transfer.ioBuffer,
                    remainingBudget
            );
            transfer.bytesWritten += written;
            transfer.touch(SystemClock.elapsedRealtime());
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "Failed writing blob chunk", t);
            activeTransfers.remove(token);
            transfer.sink.abort();
            showSaveFailedToast();
            return false;
        }
    }

    private boolean finishTransferOnIoThread(@NonNull String token) {
        ActiveTransfer transfer = activeTransfers.remove(token);
        if (transfer == null) {
            return false;
        }
        if (!originAllowedSupplier.getAsBoolean()) {
            transfer.sink.abort();
            showSaveFailedToast();
            return false;
        }
        Context loc = LocaleHelper.wrap(appContext);
        try {
            String message = transfer.sink.commit(loc);
            showToast(message);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "Failed committing downloaded file", t);
            transfer.sink.abort();
            showToast(loc.getString(R.string.toast_save_failed));
            return false;
        }
    }

    private void abortTransferOnIoThread(@NonNull String token) {
        PendingAuthorization pending = pendingTokens.remove(token);
        ActiveTransfer transfer = activeTransfers.remove(token);
        if (transfer != null) {
            transfer.sink.abort();
        }
        if (pending != null || transfer != null) {
            showSaveFailedToast();
        }
    }

    private void abortAllActiveTransfersOnIoThread() {
        Iterator<Map.Entry<String, ActiveTransfer>> it = activeTransfers.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, ActiveTransfer> entry = it.next();
            it.remove();
            entry.getValue().sink.abort();
        }
    }

    private void saveDataUrlOnIoThread(
            @NonNull String dataUrl,
            @Nullable String suggestedName,
            @Nullable String fallbackMime
    ) {
        Context loc = LocaleHelper.wrap(appContext);
        DownloadSink sink = null;
        try {
            DataUrlHeader header = parseDataUrlHeader(dataUrl, fallbackMime);
            String safeName = sanitizeFileName(suggestedName, header.mimeType());
            sink = openDownloadSink(safeName, header.mimeType());

            if (header.base64()) {
                byte[] buffer = new byte[IO_BUFFER_SIZE];
                streamBase64ToOutput(
                        dataUrl,
                        header.payloadOffset(),
                        dataUrl.length(),
                        sink.outputStream(),
                        buffer,
                        MAX_DOWNLOAD_BYTES
                );
            } else {
                streamPercentDecodedToOutput(
                        dataUrl,
                        header.payloadOffset(),
                        dataUrl.length(),
                        sink.outputStream(),
                        MAX_DOWNLOAD_BYTES
                );
            }

            String savedMessage = sink.commit(loc);
            showToast(savedMessage);
        } catch (Throwable t) {
            Log.e(TAG, "Failed saving data URL", t);
            if (sink != null) {
                sink.abort();
            }
            showToast(loc.getString(R.string.toast_save_failed));
        }
    }

    @NonNull
    @SuppressWarnings("deprecation")
    private DownloadSink openDownloadSink(@NonNull String safeName, @NonNull String resolvedMime) throws IOException {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
            values.put(MediaStore.Downloads.MIME_TYPE, resolvedMime);
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/DrGemini");
            values.put(MediaStore.Downloads.IS_PENDING, 1);

            ContentResolver resolver = appContext.getContentResolver();
            Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) {
                throw new IOException("MediaStore insert returned null");
            }
            OutputStream out;
            try {
                out = resolver.openOutputStream(uri);
            } catch (Throwable t) {
                try {
                    resolver.delete(uri, null, null);
                } catch (Throwable ignored) {
                }
                if (t instanceof IOException ioe) {
                    throw ioe;
                }
                throw new IOException("Unable to open MediaStore OutputStream", t);
            }
            if (out == null) {
                try {
                    resolver.delete(uri, null, null);
                } catch (Throwable ignored) {
                }
                throw new IOException("Unable to open MediaStore OutputStream");
            }
            return new DownloadSink() {
                private boolean closed = false;

                @NonNull
                @Override
                public OutputStream outputStream() {
                    return out;
                }

                @NonNull
                @Override
                public String commit(@NonNull Context localizedContext) throws IOException {
                    out.flush();
                    out.close();
                    closed = true;
                    ContentValues publishValues = new ContentValues();
                    publishValues.put(MediaStore.Downloads.IS_PENDING, 0);
                    resolver.update(uri, publishValues, null, null);
                    return localizedContext.getString(R.string.toast_saved_downloads_dir, safeName);
                }

                @Override
                public void abort() {
                    if (!closed) {
                        closed = true;
                        try {
                            out.close();
                        } catch (Throwable ignored) {
                        }
                    }
                    try {
                        resolver.delete(uri, null, null);
                    } catch (Throwable ignored) {
                    }
                }
            };
        }

        File publicDir = new File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "DrGemini"
        );
        File fallbackDir = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        File outFile;
        FileOutputStream fos;
        if (publicDir.exists() || publicDir.mkdirs()) {
            File candidate = resolveUniqueFile(publicDir, safeName);
            try {
                fos = new FileOutputStream(candidate);
                outFile = candidate;
            } catch (IOException | SecurityException e) {
                if (fallbackDir == null || (!fallbackDir.exists() && !fallbackDir.mkdirs())) {
                    throw e;
                }
                outFile = resolveUniqueFile(fallbackDir, safeName);
                fos = new FileOutputStream(outFile);
            }
        } else {
            if (fallbackDir == null || (!fallbackDir.exists() && !fallbackDir.mkdirs())) {
                throw new IOException("Downloads directory unavailable");
            }
            outFile = resolveUniqueFile(fallbackDir, safeName);
            fos = new FileOutputStream(outFile);
        }
        final File finalOutFile = outFile;
        final FileOutputStream finalFos = fos;
        return new DownloadSink() {
            private boolean closed = false;

            @NonNull
            @Override
            public OutputStream outputStream() {
                return finalFos;
            }

            @NonNull
            @Override
            public String commit(@NonNull Context localizedContext) throws IOException {
                finalFos.flush();
                finalFos.close();
                closed = true;
                return localizedContext.getString(R.string.toast_download_saved, finalOutFile.getName());
            }

            @Override
            public void abort() {
                if (!closed) {
                    closed = true;
                    try {
                        finalFos.close();
                    } catch (Throwable ignored) {
                    }
                }
                if (finalOutFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    finalOutFile.delete();
                }
            }
        };
    }

    @NonNull
    static File resolveUniqueFile(@NonNull File dir, @NonNull String fileName) {
        File candidate = new File(dir, fileName);
        if (!candidate.exists()) {
            return candidate;
        }
        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        String ext = dot > 0 ? fileName.substring(dot) : "";
        for (int i = 1; i <= 999; i++) {
            File next = new File(dir, base + "_" + i + ext);
            if (!next.exists()) {
                return next;
            }
        }
        return new File(dir, base + "_" + System.currentTimeMillis() + ext);
    }

    private void prunePendingTokens(long nowElapsedMs) {
        Iterator<Map.Entry<String, PendingAuthorization>> it = pendingTokens.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, PendingAuthorization> entry = it.next();
            if ((nowElapsedMs - entry.getValue().createdElapsedMs()) > SESSION_TTL_MS) {
                it.remove();
            }
        }
    }

    private void pruneStaleTransfersOnIoThread(long nowElapsedMs) {
        Iterator<Map.Entry<String, ActiveTransfer>> it = activeTransfers.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, ActiveTransfer> entry = it.next();
            if ((nowElapsedMs - entry.getValue().lastTouchElapsedMs) > SESSION_TTL_MS) {
                it.remove();
                entry.getValue().sink.abort();
            }
        }
    }

    static boolean isValidTokenFormat(@Nullable String token) {
        if (token == null || token.length() != TOKEN_HEX_LENGTH) {
            return false;
        }
        for (int i = 0; i < TOKEN_HEX_LENGTH; i++) {
            char c = token.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    @NonNull
    static String resolveBlobMime(@Nullable String suggestedMime, @Nullable String blobMime) {
        String cleanSuggested = cleanMime(suggestedMime);
        String cleanBlob = cleanMime(blobMime);
        if (!cleanSuggested.isEmpty() && !"application/octet-stream".equals(cleanSuggested)) {
            return cleanSuggested;
        }
        if (!cleanBlob.isEmpty()) {
            return cleanBlob;
        }
        return !cleanSuggested.isEmpty() ? cleanSuggested : "application/octet-stream";
    }

    @NonNull
    private static String cleanMime(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String clean = raw.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        int slash = clean.indexOf('/');
        if (slash <= 0 || slash >= clean.length() - 1 || clean.indexOf('/', slash + 1) >= 0) {
            return "";
        }
        if (!isValidMimeToken(clean, 0, slash) || !isValidMimeToken(clean, slash + 1, clean.length())) {
            return "";
        }
        return clean;
    }

    private static boolean isValidMimeToken(@NonNull String s, int start, int end) {
        if (end <= start) {
            return false;
        }
        for (int i = start; i < end; i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '!' || c == '#' || c == '$' || c == '&'
                    || c == '^' || c == '_' || c == '.' || c == '+' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    record DataUrlHeader(@NonNull String mimeType, boolean base64, int payloadOffset) {
    }

    @NonNull
    static DataUrlHeader parseDataUrlHeader(@NonNull CharSequence dataUrl, @Nullable String fallbackMime)
            throws IOException {
        if (dataUrl.length() < 6 || !CharSequenceUtil.regionMatchesIgnoreCase(dataUrl, 0, "data:", 5)) {
            throw new IOException("Invalid data URL scheme");
        }
        int headerLimit = Math.min(dataUrl.length(), MAX_DATA_URL_HEADER_LENGTH);
        int commaIndex = CharSequenceUtil.indexOf(dataUrl, ',', 5, headerLimit);
        if (commaIndex < 0) {
            throw new IOException("Missing comma delimiter in data URL");
        }
        String header = dataUrl.subSequence(5, commaIndex).toString();
        boolean isBase64 = false;
        String extractedMime = "";

        if (!header.isEmpty()) {
            String[] parts = header.split(";");
            for (int i = 0; i < parts.length; i++) {
                String token = parts[i].trim();
                if (token.isEmpty()) continue;
                if ("base64".equalsIgnoreCase(token)) {
                    isBase64 = true;
                } else if (i == 0 && !token.contains("=")) {
                    extractedMime = cleanMime(token);
                }
            }
        }

        String resolvedMime = extractedMime;
        if (resolvedMime.isEmpty()) {
            String cleanFallback = cleanMime(fallbackMime);
            if (!cleanFallback.isEmpty() && !"application/octet-stream".equals(cleanFallback)) {
                resolvedMime = cleanFallback;
            } else {
                resolvedMime = isBase64 ? "application/octet-stream" : "text/plain";
            }
        }
        return new DataUrlHeader(resolvedMime, isBase64, commaIndex + 1);
    }

    static long streamBase64ToOutput(
            @NonNull CharSequence source,
            int start,
            int end,
            @NonNull OutputStream out,
            @NonNull byte[] buffer,
            long maxBytes
    ) throws IOException {
        if (maxBytes < 0L) {
            throw new IOException("Download exceeds maximum allowed size");
        }
        byte[] workBuf = buffer.length >= 3 ? buffer : new byte[IO_BUFFER_SIZE];
        int outPos = 0;
        long totalWritten = 0L;
        int bits = 0;
        int dataChars = 0;
        int padChars = 0;
        boolean finished = false;

        int i = start;
        while (i < end) {
            char c = source.charAt(i++);
            if (c == '%' && i + 1 < end) {
                int hi = asciiHexDigit(source.charAt(i));
                int lo = asciiHexDigit(source.charAt(i + 1));
                if (hi >= 0 && lo >= 0) {
                    c = (char) ((hi << 4) | lo);
                    i += 2;
                }
            }
            if (c == ' ' || c == '\n' || c == '\r' || c == '\t') {
                continue;
            }
            if (finished) {
                throw new IOException("Malformed Base64 payload: trailing data after padding");
            }
            if (c == '=') {
                if (dataChars < 2) {
                    throw new IOException("Malformed Base64 payload: unexpected padding");
                }
                padChars++;
                if (dataChars + padChars == 4) {
                    int emit = dataChars == 2 ? 1 : 2;
                    if ((maxBytes - totalWritten - outPos) < emit) {
                        throw new IOException("Download exceeds maximum allowed size");
                    }
                    if (outPos + emit > workBuf.length) {
                        out.write(workBuf, 0, outPos);
                        totalWritten += outPos;
                        outPos = 0;
                    }
                    if (dataChars == 2) {
                        workBuf[outPos++] = (byte) (bits >> 4);
                    } else {
                        workBuf[outPos++] = (byte) (bits >> 10);
                        workBuf[outPos++] = (byte) (bits >> 2);
                    }
                    bits = 0;
                    dataChars = 0;
                    padChars = 0;
                    finished = true;
                }
                continue;
            }
            if (padChars > 0) {
                throw new IOException("Malformed Base64 payload: incomplete padding");
            }
            int val = base64Value(c);
            if (val < 0) {
                throw new IOException("Malformed Base64 payload: invalid character");
            }
            bits = (bits << 6) | val;
            dataChars++;
            if (dataChars == 4) {
                if ((maxBytes - totalWritten - outPos) < 3) {
                    throw new IOException("Download exceeds maximum allowed size");
                }
                if (outPos + 3 > workBuf.length) {
                    out.write(workBuf, 0, outPos);
                    totalWritten += outPos;
                    outPos = 0;
                }
                workBuf[outPos++] = (byte) (bits >> 16);
                workBuf[outPos++] = (byte) (bits >> 8);
                workBuf[outPos++] = (byte) bits;
                bits = 0;
                dataChars = 0;
            }
        }

        if (padChars > 0) {
            throw new IOException("Malformed Base64 payload: incomplete padding");
        }
        if (dataChars == 1) {
            throw new IOException("Malformed Base64 payload: dangling base64 character");
        }
        if (dataChars == 2 || dataChars == 3) {
            int emit = dataChars == 2 ? 1 : 2;
            if ((maxBytes - totalWritten - outPos) < emit) {
                throw new IOException("Download exceeds maximum allowed size");
            }
            if (outPos + emit > workBuf.length) {
                out.write(workBuf, 0, outPos);
                totalWritten += outPos;
                outPos = 0;
            }
            if (dataChars == 2) {
                workBuf[outPos++] = (byte) (bits >> 4);
            } else {
                workBuf[outPos++] = (byte) (bits >> 10);
                workBuf[outPos++] = (byte) (bits >> 2);
            }
        }
        if (outPos > 0) {
            out.write(workBuf, 0, outPos);
            totalWritten += outPos;
        }
        return totalWritten;
    }

    private static int base64Value(char c) {
        if (c >= 'A' && c <= 'Z') return c - 'A';
        if (c >= 'a' && c <= 'z') return c - 'a' + 26;
        if (c >= '0' && c <= '9') return c - '0' + 52;
        if (c == '+' || c == '-') return 62;
        if (c == '/' || c == '_') return 63;
        return -1;
    }

    private static int asciiHexDigit(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }

    static long streamPercentDecodedToOutput(
            @NonNull CharSequence source,
            int start,
            int end,
            @NonNull OutputStream out,
            long maxBytes
    ) throws IOException {
        if (maxBytes < 0L) {
            throw new IOException("Download exceeds maximum allowed size");
        }
        byte[] buf = new byte[TEXT_DECODE_BUFFER_SIZE];
        int pos = 0;
        long totalWritten = 0L;

        int i = start;
        while (i < end) {
            if (pos > buf.length - 4) {
                if ((maxBytes - totalWritten) < pos) {
                    throw new IOException("Download exceeds maximum allowed size");
                }
                out.write(buf, 0, pos);
                totalWritten += pos;
                pos = 0;
            }
            char c = source.charAt(i);
            if (c == '%' && i + 2 < end) {
                int hi = asciiHexDigit(source.charAt(i + 1));
                int lo = asciiHexDigit(source.charAt(i + 2));
                if (hi >= 0 && lo >= 0) {
                    buf[pos++] = (byte) ((hi << 4) | lo);
                    i += 3;
                    continue;
                }
            }
            int cp;
            if (Character.isHighSurrogate(c)
                    && i + 1 < end
                    && Character.isLowSurrogate(source.charAt(i + 1))) {
                cp = Character.toCodePoint(c, source.charAt(i + 1));
                i += 2;
            } else if (Character.isSurrogate(c)) {
                cp = 0xFFFD;
                i += 1;
            } else {
                cp = c;
                i += 1;
            }
            if (cp <= 0x7F) {
                buf[pos++] = (byte) cp;
            } else if (cp <= 0x7FF) {
                buf[pos++] = (byte) (0xC0 | (cp >> 6));
                buf[pos++] = (byte) (0x80 | (cp & 0x3F));
            } else if (cp <= 0xFFFF) {
                buf[pos++] = (byte) (0xE0 | (cp >> 12));
                buf[pos++] = (byte) (0x80 | ((cp >> 6) & 0x3F));
                buf[pos++] = (byte) (0x80 | (cp & 0x3F));
            } else {
                buf[pos++] = (byte) (0xF0 | (cp >> 18));
                buf[pos++] = (byte) (0x80 | ((cp >> 12) & 0x3F));
                buf[pos++] = (byte) (0x80 | ((cp >> 6) & 0x3F));
                buf[pos++] = (byte) (0x80 | (cp & 0x3F));
            }
        }

        if (pos > 0) {
            if ((maxBytes - totalWritten) < pos) {
                throw new IOException("Download exceeds maximum allowed size");
            }
            out.write(buf, 0, pos);
            totalWritten += pos;
        }
        return totalWritten;
    }

    @NonNull
    static String sanitizeFileName(@Nullable String raw, @Nullable String mime) {
        String safeMime = mime != null ? mime.toLowerCase(Locale.ROOT) : "";
        String name = (raw == null || raw.trim().isEmpty())
                ? ""
                : raw.trim().replaceAll("[^a-zA-Z0-9._-]", "_");
        while (name.startsWith(".")) {
            name = name.substring(1);
        }
        while (name.endsWith(".")) {
            name = name.substring(0, name.length() - 1);
        }
        if (name.replace(".", "").replace("_", "").replace("-", "").isEmpty()) {
            name = "gemini_" + System.currentTimeMillis();
        }
        if (name.toLowerCase(Locale.ROOT).endsWith(".bin") && !safeMime.isEmpty()
                && !"application/octet-stream".equals(safeMime)) {
            String ext = extensionForMime(safeMime);
            if (!ext.isEmpty()) {
                name = name.substring(0, name.length() - 4) + ext;
            }
        } else if (!name.contains(".")) {
            name += extensionForMime(safeMime);
        }
        if (name.length() > MAX_FILENAME_LENGTH) {
            int dot = name.lastIndexOf('.');
            if (dot > 0 && (name.length() - dot) <= 16) {
                String ext = name.substring(dot);
                int maxBase = MAX_FILENAME_LENGTH - ext.length();
                name = name.substring(0, Math.max(1, maxBase)) + ext;
            } else {
                name = name.substring(0, MAX_FILENAME_LENGTH);
            }
        }
        return name;
    }

    @NonNull
    private static String extensionForMime(@NonNull String lowerMime) {
        if (lowerMime.contains("png")) return ".png";
        if (lowerMime.contains("jpeg") || lowerMime.contains("jpg")) return ".jpg";
        if (lowerMime.contains("webp")) return ".webp";
        if (lowerMime.contains("gif")) return ".gif";
        if (lowerMime.contains("svg")) return ".svg";
        if (lowerMime.contains("pdf")) return ".pdf";
        if (lowerMime.contains("zip")) return ".zip";
        if (lowerMime.contains("csv")) return ".csv";
        if (lowerMime.contains("json")) return ".json";
        if (lowerMime.contains("markdown")) return ".md";
        if (lowerMime.contains("html")) return ".html";
        if (lowerMime.contains("mp4")) return ".mp4";
        if ("audio/mpeg".equals(lowerMime) || lowerMime.contains("mp3")) return ".mp3";
        if ("video/mpeg".equals(lowerMime)) return ".mpeg";
        if (lowerMime.contains("wav")) return ".wav";
        if (lowerMime.contains("text")) return ".txt";
        return "";
    }

    private void sendReply(@NonNull Consumer<String> replySender, @NonNull String token, @NonNull String status) {
        mainHandler.post(() -> {
            try {
                replySender.accept(token + "|" + status);
            } catch (Throwable t) {
                Log.w(TAG, "Unable to deliver WebMessage reply", t);
            }
        });
    }

    private void showSaveFailedToast() {
        Context loc = LocaleHelper.wrap(appContext);
        showToast(loc.getString(R.string.toast_save_failed));
    }

    private void showToast(@NonNull String message) {
        mainHandler.post(() -> Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show());
    }

    private static final class CharSequenceUtil {
        static int indexOf(@NonNull CharSequence seq, char target, int start, int end) {
            for (int i = start; i < end; i++) {
                if (seq.charAt(i) == target) {
                    return i;
                }
            }
            return -1;
        }

        static boolean regionMatchesIgnoreCase(
                @NonNull CharSequence seq,
                int offset,
                @NonNull String other,
                int len
        ) {
            if (offset < 0 || offset + len > seq.length() || len > other.length()) {
                return false;
            }
            for (int i = 0; i < len; i++) {
                char c1 = Character.toLowerCase(seq.charAt(offset + i));
                char c2 = Character.toLowerCase(other.charAt(i));
                if (c1 != c2) {
                    return false;
                }
            }
            return true;
        }
    }
}
