package com.everyonesoftware.tuber.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.View;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Opt-in app events only. No logcat, exception text, provider data, or network transport. */
public final class TvDiagnostics {
    public enum Event {
        BUILD, ANDROID_API, HOME, SEARCH, HISTORY, SUBSCRIPTIONS, LIKES, PLAYLISTS, SETTINGS,
        HOME_REFRESH, FEED_REFRESH, SEARCH_SUBMIT, ACCOUNT_OPEN, ACCOUNT_ERROR("WARN"),
        HOME_ERROR("WARN"), FEED_ERROR("WARN"), LIBRARY_ERROR("WARN"), SEARCH_ERROR("WARN"),
        UPDATE_CHECK, UPDATE_DOWNLOAD, UPDATE_INSTALL, UPDATE_ERROR("WARN"),
        PLAY_OPEN, PLAY_CLOSE, PLAY_RETRY, PLAY_RESOLVED, PLAY_BUFFERING, PLAY_READY,
        PLAY_FIRST_FRAME, PLAY_ENDED, PLAY_RESUME, PLAY_PAUSE, PLAY_SEEK, PLAY_QUALITY, PLAY_SPEED,
        PLAY_RESOLVE_ERROR("ERROR"), PLAY_PLAYER_ERROR("ERROR");

        final String level;
        Event() { this("INFO"); }
        Event(String level) { this.level = level; }
    }

    private static volatile Store store;

    static synchronized void start(Context context) {
        if (Build.VERSION.SDK_INT >= 29 && store == null) store = new Store(context.getApplicationContext());
    }

    public static void record(Event event) {
        var current = store;
        if (current != null) current.record(event, "");
    }

    public static void playerError(int code) {
        var current = store;
        if (current != null) current.record(Event.PLAY_PLAYER_ERROR, Integer.toString(code));
    }

    static void show(Activity activity) {
        start(activity);
        var current = store;
        if (current == null) {
            new AlertDialog.Builder(activity).setTitle(R.string.tv_diagnostics)
                    .setMessage(R.string.tv_diagnostics_unavailable).setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        var body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        int padding = TvAppearance.dp(body, 24);
        body.setPadding(padding, 0, padding, 0);
        var toggle = new CheckBox(activity);
        toggle.setText(R.string.tv_diagnostics_adb);
        toggle.setChecked(current.enabled);
        body.addView(toggle);
        var description = new TextView(activity);
        description.setText(R.string.tv_diagnostics_description);
        body.addView(description);
        var failure = new TextView(activity);
        failure.setText(current.failureLabel());
        failure.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        failure.setVisibility(current.failed ? View.VISIBLE : View.GONE);
        body.addView(failure);
        var dialog = new AlertDialog.Builder(activity).setTitle(R.string.tv_diagnostics).setView(body)
                .setNeutralButton(R.string.tv_diagnostics_clear, null).setPositiveButton(android.R.string.ok, null).create();
        dialog.setOnShowListener(window -> {
            var clear = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            var ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            toggle.setId(View.generateViewId());
            clear.setId(View.generateViewId());
            ok.setId(View.generateViewId());
            toggle.setNextFocusDownId(clear.getId());
            clear.setNextFocusUpId(toggle.getId());
            ok.setNextFocusUpId(toggle.getId());
            clear.setNextFocusRightId(ok.getId());
            ok.setNextFocusLeftId(clear.getId());
            var busy = new boolean[1];
            var done = (Runnable) () -> activity.runOnUiThread(() -> {
                if (!dialog.isShowing()) return;
                busy[0] = false;
                toggle.setChecked(current.enabled);
                failure.setText(current.failureLabel());
                failure.setVisibility(current.failed ? View.VISIBLE : View.GONE);
            });
            toggle.setOnClickListener(view -> {
                boolean requested = toggle.isChecked();
                toggle.setChecked(current.enabled);
                if (busy[0]) return;
                busy[0] = true;
                current.change(requested, done);
            });
            clear.setOnClickListener(view -> {
                if (busy[0]) return;
                busy[0] = true;
                current.clear(done);
            });
            toggle.requestFocus();
        });
        dialog.show();
    }

    @android.annotation.TargetApi(29)
    private static final class Store {
        private static final String PATH = Environment.DIRECTORY_DOWNLOADS + "/Tuber/diagnostics/";
        private static final String NAME = "tuber-tv.txt";
        private static final String ENABLED = "shared_enabled";
        private static final Uri DOWNLOADS = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        private final Context context;
        private final SharedPreferences preferences;
        private final Path consent;
        private final ContentResolver resolver;
        private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1);
        private final Semaphore queue = new Semaphore(128);
        private volatile boolean enabled;
        private volatile boolean failed;
        private volatile boolean offUnconfirmed;
        private Uri file;
        private int size;

        Store(Context context) {
            this.context = context;
            resolver = context.getContentResolver();
            preferences = context.getSharedPreferences("tv_diagnostics", Context.MODE_PRIVATE);
            consent = context.getFilesDir().toPath().resolve("tv-diagnostics-consent");
            enabled = permitted(preferences.getBoolean(ENABLED, false), consent);
            worker.execute(() -> safe(() -> {
                if (enabled) {
                    prune(0);
                    header(System.currentTimeMillis());
                } else remove();
            }));
            worker.scheduleWithFixedDelay(() -> safe(() -> {
                if (enabled) prune(0);
                else if (offUnconfirmed) disable();
                else if (failed) remove();
            }), 1, 1, TimeUnit.HOURS);
        }

        void record(Event event, String detail) {
            if (!enabled || !queue.tryAcquire()) return;
            long time = System.currentTimeMillis();
            worker.execute(() -> {
                try {
                    if (enabled) safe(() -> {
                        if (file == null) header(time);
                        append(time, event, detail);
                    });
                } finally { queue.release(); }
            });
        }

        void change(boolean requested, Runnable done) {
            worker.execute(() -> {
                safe(() -> {
                    if (requested && !enabled) {
                        if (offUnconfirmed) disable();
                        else remove();
                        Files.deleteIfExists(consent);
                        try {
                            header(System.currentTimeMillis());
                            if (!preferences.edit().putBoolean(ENABLED, true).commit()) throw new IOException();
                            Files.createFile(consent);
                        } catch (IOException | RuntimeException error) {
                            remove();
                            throw error;
                        }
                        enabled = true;
                    } else if (!requested) disable();
                });
                done.run();
            });
        }

        void clear(Runnable done) {
            worker.execute(() -> {
                safe(() -> { if (offUnconfirmed) disable(); else remove(); });
                done.run();
            });
        }

        private int failureLabel() {
            return offUnconfirmed ? R.string.tv_diagnostics_off_unconfirmed : R.string.tv_diagnostics_failed;
        }

        private void disable() throws IOException {
            revoke(() -> { enabled = false; offUnconfirmed = true; }, () -> {
                revokeConsent(() -> Files.deleteIfExists(consent), () -> {
                    if (!preferences.edit().putBoolean(ENABLED, false).commit()) throw new IOException();
                });
                offUnconfirmed = false;
            }, this::remove);
        }

        private void header(long now) throws IOException {
            try {
                String version = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
                if (version != null && version.matches("0\\.1\\.[0-9]{1,9}(-dev)?")) append(now, Event.BUILD, version);
            } catch (android.content.pm.PackageManager.NameNotFoundException ignored) { }
            append(now, Event.ANDROID_API, Integer.toString(Build.VERSION.SDK_INT));
        }

        private Uri find() throws IOException {
            try (var rows = resolver.query(DOWNLOADS, new String[]{MediaStore.MediaColumns._ID},
                    "relative_path=? AND _display_name=? AND owner_package_name=?",
                    new String[]{PATH, NAME, context.getPackageName()}, null)) {
                if (rows == null) throw new IOException();
                return rows.moveToFirst() ? ContentUris.withAppendedId(DOWNLOADS, rows.getLong(0)) : null;
            }
        }

        private Uri create() throws IOException {
            var values = new ContentValues();
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, PATH);
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, NAME);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            Uri inserted = resolver.insert(DOWNLOADS, values);
            if (inserted == null) throw new IOException();
            // MediaStore can disambiguate a name already claimed by another file. Never use or delete that file.
            try {
                Uri actual = find();
                if (actual != null && ContentUris.parseId(actual) == ContentUris.parseId(inserted)) return actual;
            } catch (IOException | RuntimeException error) {
                resolver.delete(inserted, null, null);
                throw error;
            }
            resolver.delete(inserted, null, null);
            throw new IOException();
        }

        private void append(long time, Event event, String detail) throws IOException {
            byte[] row = (Instant.ofEpochMilli(time) + " " + event.level + " " + event
                    + (detail.isEmpty() ? "" : " " + detail) + "\n").getBytes(StandardCharsets.US_ASCII);
            if (file == null || size + row.length > TvDiagnosticRetention.MAX_BYTES) {
                prune(row.length + 4096);
                if (file == null) file = create();
            }
            write("wa", row);
            size += row.length;
        }

        private void prune(int reserve) throws IOException {
            file = find();
            size = 0;
            if (file == null) return;
            byte[] previous;
            try (var input = resolver.openInputStream(file); var bytes = new ByteArrayOutputStream()) {
                if (input == null) throw new IOException();
                var buffer = new byte[8192];
                for (int count; (count = input.read(buffer)) != -1 && bytes.size() <= TvDiagnosticRetention.MAX_BYTES;) {
                    bytes.write(buffer, 0, count);
                }
                previous = bytes.toByteArray();
            }
            byte[] retained = TvDiagnosticRetention.retain(previous, System.currentTimeMillis(), reserve);
            if (retained.length != previous.length) write("rwt", retained);
            size = retained.length;
        }

        private void write(String mode, byte[] rows) throws IOException {
            try (var output = resolver.openOutputStream(file, mode)) {
                if (output == null) throw new IOException();
                output.write(rows);
            }
        }

        private void remove() throws IOException {
            Uri existing = find();
            if (existing != null && resolver.delete(existing, null, null) != 1) throw new IOException();
            file = null;
            size = 0;
        }

        private void safe(Operation operation) {
            try {
                operation.run();
                failed = false;
            } catch (IOException | RuntimeException unavailable) {
                failed = true;
                file = null;
                size = 0;
            }
        }

    }

    static void revoke(Runnable stop, Operation persist, Operation remove) throws IOException {
        stop.run();
        try { persist.run(); }
        finally { remove.run(); }
    }

    // Cold start requires both opt-in proofs. Either independent revocation is enough to keep it off.
    static boolean permitted(boolean preference, Path consent) {
        return preference && Files.isRegularFile(consent, java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }

    static void revokeConsent(Operation removeMarker, Operation saveOff) throws IOException {
        boolean revoked = false;
        try { removeMarker.run(); revoked = true; }
        catch (IOException | RuntimeException failed) { /* Still try the independent preference. */ }
        try { saveOff.run(); revoked = true; }
        catch (IOException | RuntimeException failed) { /* Either proof being absent fails closed. */ }
        if (!revoked) throw new IOException();
    }

    interface Operation { void run() throws IOException; }
}
