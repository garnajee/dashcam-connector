package io.github.garnajee.dashcamconnector;

import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.util.AtomicFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** A bounded, private record of technical events. All file access is serialized off the UI thread. */
final class DiagnosticsLog {
    private static final String FILE_NAME = "diagnostics.log";
    private static final int MAX_BYTES = 48 * 1024;
    private static final int MAX_DETAILS_CHARS = 2048;
    private static final Pattern CATEGORY = Pattern.compile("[a-z][a-z0-9_-]{0,31}");
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_+-]{1,48}");
    private static final Pattern STATUS = Pattern.compile("-?[0-9]{1,10}");
    private static final Pattern VERSION = Pattern.compile("[0-9]{1,4}(?:\\.[0-9]{1,4}){0,3}");
    private static final Pattern CAUSES = Pattern.compile("[A-Za-z][A-Za-z0-9_+-]{0,47}(?:[.,][A-Za-z][A-Za-z0-9_+-]{0,47}){0,4}");

    private static volatile DiagnosticsLog instance;
    private final Context app;
    private final Executor main;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(work -> {
        Thread thread = new Thread(work, "dashcam-diagnostics");
        thread.setDaemon(true);
        return thread;
    });
    private StringBuilder pending;

    static synchronized DiagnosticsLog initialize(Context context) {
        if (instance == null) {
            long start = SystemClock.elapsedRealtime();
            DiagnosticsLog log = new DiagnosticsLog(context.getApplicationContext());
            log.worker.execute(() -> log.noteStartup(start));
            instance = log;
        }
        return instance;
    }

    private DiagnosticsLog(Context app) {
        this.app = app;
        main = app.getMainExecutor();
    }

    /** Details are allowlisted key=value codes. Callers must never pass raw device or user data. */
    static void record(String category, String sanitizedDetails) {
        DiagnosticsLog log = instance;
        if (log == null || category == null || !CATEGORY.matcher(category).matches()) return;
        log.enqueue(entry(category, sanitizedDetails));
    }

    /** Delivers the latest text or null on I/O failure to the main thread. */
    synchronized void read(Consumer<String> complete) {
        // Seal the current group so events queued later cannot cross this read.
        pending = null;
        worker.execute(() -> {
            String result = null;
            try {
                result = readFile(file());
            } catch (IOException | SecurityException ignored) {
                // The caller can display an error without exposing an exception message.
            }
            String latest = result;
            main.execute(() -> complete.accept(latest));
        });
    }

    /** The result is posted after any earlier enqueued events have been cleared. */
    synchronized void clear(Consumer<Boolean> complete) {
        pending = null;
        worker.execute(() -> {
            boolean cleared = false;
            try {
                AtomicFile file = file();
                file.delete();
                cleared = readFile(file).isEmpty();
            } catch (IOException | SecurityException ignored) {
                // Avoid exposing filesystem details in the result.
            }
            boolean success = cleared;
            main.execute(() -> complete.accept(success));
        });
    }

    /** Writes the selected snapshot to the document explicitly created by the user. */
    void exportTo(Uri document, String snapshot, Consumer<Boolean> complete) {
        worker.execute(() -> {
            boolean success = writeDocument(document, snapshot);
            main.execute(() -> complete.accept(success));
        });
    }

    private boolean writeDocument(Uri document, String snapshot) {
        try (OutputStream output = app.getContentResolver().openOutputStream(document, "wt")) {
            if (output == null) return false;
            output.write(snapshot.getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (IOException | SecurityException | IllegalArgumentException ignored) {
            return false;
        }
    }

    private synchronized void enqueue(String entry) {
        if (pending != null) {
            pending.append(entry);
            if (pending.length() > MAX_BYTES * 2) {
                pending.delete(0, tailStart(pending, pending.length()));
            }
            return;
        }
        StringBuilder batch = new StringBuilder(entry);
        pending = batch;
        worker.execute(() -> writeBatch(batch));
    }

    private void writeBatch(StringBuilder batch) {
        String entries;
        synchronized (this) {
            if (pending == batch) pending = null;
            entries = batch.toString();
        }
        append(entries);
    }

    @SuppressWarnings("deprecation")
    private void noteStartup(long start) {
        String version = "";
        try {
            String value = app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName;
            if (value != null && VERSION.matcher(value).matches()) version = "version=" + value + " ";
        } catch (PackageManager.NameNotFoundException | SecurityException ignored) {
            // The SDK level is still useful if the app version is unavailable.
        }
        append(entry("app_start", version + "sdk=" + Build.VERSION.SDK_INT
                + " elapsedMs=" + (SystemClock.elapsedRealtime() - start)));
    }

    private static String entry(String category, String details) {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS) + " " + category
                + filterDetails(details) + "\n";
    }

    private static int tailStart(CharSequence text, int length) {
        for (int index = length - MAX_BYTES - 1; index < length; index++) {
            if (text.charAt(index) == '\n') return index + 1;
        }
        return length;
    }

    private void append(String entries) {
        try {
            AtomicFile file = file();
            String text = readFile(file) + entries;
            if (text.length() > MAX_BYTES) text = text.substring(tailStart(text, text.length()));
            FileOutputStream output = file.startWrite();
            try {
                output.write(text.getBytes(StandardCharsets.US_ASCII));
                file.finishWrite(output);
            } catch (IOException | SecurityException error) {
                file.failWrite(output);
                throw error;
            }
        } catch (IOException | SecurityException ignored) {
            // Camera operations remain usable if diagnostic storage is unavailable.
        }
    }

    private AtomicFile file() {
        return new AtomicFile(new File(app.getNoBackupFilesDir(), FILE_NAME));
    }

    private static String readFile(AtomicFile file) throws IOException {
        try (FileInputStream input = file.openRead()) {
            FileChannel channel = input.getChannel();
            long length = channel.size();
            long offset = Math.max(0, length - MAX_BYTES);
            channel.position(offset);
            ByteBuffer bytes = ByteBuffer.allocate((int) (length - offset));
            while (bytes.hasRemaining() && channel.read(bytes) >= 0) {
                // Read the bounded tail regardless of the file's current size.
            }
            String text = new String(bytes.array(), 0, bytes.position(), StandardCharsets.US_ASCII);
            if (offset == 0) return text;
            int newline = text.indexOf('\n');
            return newline < 0 ? "" : text.substring(newline + 1);
        } catch (FileNotFoundException error) {
            if (file.getBaseFile().exists()) throw error;
            return "";
        }
    }

    private static String filterDetails(String details) {
        if (details == null || details.length() > MAX_DETAILS_CHARS) return "";
        StringBuilder safe = new StringBuilder();
        for (String field : details.split("\\s+")) {
            int separator = field.indexOf('=');
            if (separator <= 0) continue;
            String key = field.substring(0, separator);
            String value = field.substring(separator + 1);
            if (allowedField(key, value)) safe.append(' ').append(field);
        }
        return safe.toString();
    }

    private static boolean allowedField(String key, String value) {
        return switch (key) {
            case "http_status", "camera_status", "sdk" -> STATUS.matcher(value).matches();
            case "rtsp_status" -> value.length() == 3 && value.chars().allMatch(c -> c >= '0' && c <= '9');
            case "rtsp_method" -> switch (value) {
                case "OPTIONS", "DESCRIBE", "SETUP", "PLAY", "PAUSE", "TEARDOWN", "GET_PARAMETER", "SET_PARAMETER" -> true;
                default -> false;
            };
            case "causes" -> CAUSES.matcher(value).matches();
            case "version" -> VERSION.matcher(value).matches();
            case "profile", "operation", "code", "result", "status", "reason", "stage", "channel",
                    "kind", "mode", "count", "attempt", "wifi", "local", "phase", "format", "name",
                    "state", "networkPresent", "automaticAddress", "gatewayPresent", "elapsedMs",
                    "range", "length", "command", "port", "addressMatch", "responseType",
                    "declaredStatus", "recorded", "ready", "bytes", "hostSource", "xmlRoot",
                    "link", "evidence", "redirect", "deviceIdPresent" -> TOKEN.matcher(value).matches();
            default -> false;
        };
    }
}
