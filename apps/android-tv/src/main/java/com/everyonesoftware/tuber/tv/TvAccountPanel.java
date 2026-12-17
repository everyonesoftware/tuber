package com.everyonesoftware.tuber.tv;

import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.everyonesoftware.yourtube.TvAccounts;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.qrcode.QRCodeWriter;
import java.util.Collections;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/** Remote-first account overlay. No provider data is saved to Activity state. */
final class TvAccountPanel {
    private static final int TEXT = 0xfff2f1e4, MUTED = 0xffc5cbba, ACCENT = 0xffc8df9f;
    private final LivingRoomActivity activity;
    private final TvAccounts accounts;
    private final Consumer<TvAccounts.Directory> header;
    private TvAccounts.Directory directory = new TvAccounts.Directory(Collections.emptyList());
    private Dialog dialog;
    private LinearLayout body;
    private Future<?> work;
    private int generation;
    private boolean busyCommit;
    private boolean restoreAfterDismiss;
    private boolean started;
    private int restoreGeneration;

    TvAccountPanel(LivingRoomActivity activity, Consumer<TvAccounts.Directory> header) {
        this.activity = activity;
        this.header = header;
        accounts = new TvAccounts(activity);
    }

    TvAccounts accounts() { return accounts; }

    void start() {
        started = true;
        restore();
    }

    void stop() {
        started = false;
        restoreAfterDismiss = false;
        restoreGeneration++;
        // Retire the dialog's UI owner, not a durable account commit on the credential worker.
        closeDialog();
    }

    void restore() {
        if (!started) return;
        activity.checkingAccount();
        if (dialog != null) { restoreAfterDismiss = true; return; }
        restoreAfterDismiss = false;
        int visit = ++restoreGeneration;
        TvAccounts.WORKER.execute(() -> {
            try {
                var snapshot = accounts.load();
                activity.runOnUiThread(() -> {
                    if (!ownsRestore(visit)) return;
                    if (dialog != null) { restoreAfterDismiss = true; return; }
                    update(snapshot);
                    if (snapshot.retrySignOut() != null) open(activity.getCurrentFocus());
                });
            } catch (TvAccounts.Failure ignored) {
                activity.runOnUiThread(() -> {
                    if (!ownsRestore(visit)) return;
                    if (dialog != null) { restoreAfterDismiss = true; return; }
                    activity.accountCheckFailed();
                });
            }
        });
    }

    private boolean ownsRestore(int visit) {
        return started && visit == restoreGeneration && !activity.isDestroyed() && !activity.isFinishing();
    }

    void open(View origin) {
        TvDiagnostics.record(TvDiagnostics.Event.ACCOUNT_OPEN);
        if (!started || dialog != null || activity.isFinishing()) return;
        Dialog opened = new Dialog(activity);
        dialog = opened;
        opened.requestWindowFeature(Window.FEATURE_NO_TITLE);
        opened.setCanceledOnTouchOutside(false);
        ScrollView scroll = new ScrollView(activity);
        scroll.setFocusable(false);
        body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(25), dp(20), dp(25), dp(20));
        body.setBackground(shape(0xff22291f, 0xff61705b));
        scroll.addView(body);
        opened.setContentView(scroll);
        opened.setOnDismissListener(unused -> {
            if (dialog != opened) return;
            retire();
            dialog = null;
            body = null;
            if (origin == null || !origin.isShown() || !origin.requestFocus()) activity.focusSettings();
            if (restoreAfterDismiss) restore();
        });
        Window window = opened.getWindow();
        if (window != null) window.setBackgroundDrawableResource(android.R.color.transparent);
        opened.show();
        if (window != null) {
            window.setLayout(Math.min(dp(720), activity.getResources().getDisplayMetrics().widthPixels - dp(72)),
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        reload();
    }

    private void closeDialog() {
        Dialog old = dialog;
        if (old == null) return;
        retire();
        dialog = null;
        body = null;
        old.dismiss();
    }

    private void reload() {
        start(false, R.string.account_looking_up, accounts::load, snapshot -> {
            update(snapshot);
            renderAccounts();
        }, this::reload);
    }

    private void update(TvAccounts.Directory snapshot) {
        directory = snapshot;
        if (started && !restoreAfterDismiss) header.accept(snapshot);
    }

    private void renderAccounts() {
        String retry = directory.retrySignOut();
        if (retry != null) {
            pane(R.string.account_error_title);
            text(activity.getString(R.string.account_sign_out_unrecorded), 18, false);
            action(R.string.account_retry, () -> removeAccount(retry)).requestFocus();
            action(R.string.account_back, () -> dialog.dismiss());
            return;
        }
        var current = directory.active();
        pane(current == null ? R.string.connect_youtube : R.string.switch_accounts);
        View initial = null;
        if (current != null) {
            text(activity.getString(R.string.switch_accounts_detail), 16, false);
            for (var item : directory.accounts()) {
                boolean active = item.id().equals(current.id());
                String label = activity.getString(R.string.account_profile, item.accountLabel(), item.profileLabel());
                if (active) label = activity.getString(R.string.active_account, label);
                View row = action(label, () -> {
                    if (active) dialog.dismiss();
                    else start(true, R.string.account_saving, () -> accounts.switchTo(item.id()), this::finish, this::reload);
                });
                row.setSelected(active);
                if (active) initial = row;
            }
        }
        if (directory.canAdd()) {
            View add = action(current == null ? R.string.connect_youtube : R.string.add_google_account, this::pair);
            if (initial == null) initial = add;
        }
        if (current != null) {
            action(R.string.switch_profile, () -> changeProfile(current.id()));
            action(R.string.account_sign_out, () -> confirm(current));
        }
        View back = action(R.string.account_back, () -> dialog.dismiss());
        (initial == null ? back : initial).requestFocus();
    }

    private void pair() {
        start(false, R.string.account_connecting, accounts::begin, pairing -> {
            if (pairing.expiresAtMillis() <= System.currentTimeMillis()) {
                error(R.string.account_expired, R.string.account_new_code, this::pair);
                return;
            }
            pane(R.string.account_pair);
            dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            String address = pairing.activation().getHost() + pairing.activation().getRawPath();
            text(activity.getString(R.string.account_pair_steps, address), 19, false);
            LinearLayout row = new LinearLayout(activity);
            row.setGravity(Gravity.CENTER_VERTICAL);
            var code = label(pairing.code(), 32, true);
            code.setSaveEnabled(false);
            code.setTextIsSelectable(false);
            row.addView(code, new LinearLayout.LayoutParams(0, -2, 1));
            try {
                ImageView qr = new ImageView(activity);
                qr.setContentDescription(activity.getString(R.string.account_qr_desc));
                qr.setImageBitmap(activationQr(pairing.activation().toASCIIString()));
                row.addView(qr, new LinearLayout.LayoutParams(dp(172), dp(172)));
            } catch (com.google.zxing.WriterException ignored) { /* The manual URL and code still work. */ }
            body.addView(row);
            text(activity.getString(R.string.account_waiting), 16, false);
            action(R.string.account_cancel, () -> { retire(); renderAccounts(); }).requestFocus();
            submit(false, () -> accounts.approve(pairing), this::approvedProfiles, this::pair);
        }, this::pair);
    }

    private void approvedProfiles(TvAccounts.Approval approval) {
        start(false, R.string.account_looking_up, () -> accounts.profiles(approval),
                this::renderProfiles, () -> approvedProfiles(approval));
    }

    private void changeProfile(String id) {
        // An issued token rotation must be saved even if the Activity is closed.
        start(true, R.string.account_looking_up, () -> accounts.profiles(id), choice -> {
            update(choice.directory());
            renderProfiles(choice);
        }, () -> changeProfile(id));
    }

    static Bitmap activationQr(String address) throws com.google.zxing.WriterException {
        var matrix = new QRCodeWriter().encode(address, BarcodeFormat.QR_CODE, 185, 185);
        int size = matrix.getWidth();
        int[] pixels = new int[size * size];
        for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) {
            pixels[y * size + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888);
    }

    private void renderProfiles(TvAccounts.Choice choice) {
        pane(R.string.choose_profile);
        View initial = null;
        for (int i = 0; i < choice.profiles().size(); i++) {
            int position = i;
            var profile = choice.profiles().get(i);
            String label = activity.getString(R.string.profile_kind, profile.name(), activity.getString(
                    profile.brand() ? R.string.brand_profile : R.string.personal_profile));
            View target = action(label, () -> start(true, R.string.account_saving,
                    () -> accounts.choose(choice, position), this::finish, () -> renderProfiles(choice)));
            target.setSelected(profile.selected());
            if (initial == null || profile.selected()) initial = target;
        }
        View cancel = action(R.string.account_cancel, this::renderAccounts);
        (initial == null ? cancel : initial).requestFocus();
    }

    private void confirm(TvAccounts.Account active) {
        pane(R.string.account_remove_title);
        text(activity.getString(R.string.account_remove_detail, active.accountLabel()), 18, false);
        View cancel = action(R.string.account_cancel, this::renderAccounts);
        action(R.string.account_remove_action, () -> {
            var remaining = new java.util.ArrayList<>(directory.accounts());
            remaining.removeIf(account -> account.id().equals(active.id()));
            // Clear the retiring picture immediately. The worker supplies fallback artwork after removal.
            update(new TvAccounts.Directory(remaining));
            removeAccount(active.id());
        });
        cancel.requestFocus();
    }

    private void removeAccount(String id) {
        start(true, R.string.account_removing, () -> accounts.signOut(id), this::finish, () -> removeAccount(id));
    }

    private void finish(TvAccounts.Directory snapshot) {
        update(snapshot);
        if (snapshot.retrySignOut() != null) renderAccounts();
        else dialog.dismiss();
    }

    @FunctionalInterface private interface Work<T> { T run() throws TvAccounts.Failure, InterruptedException; }

    private <T> void start(boolean commit, int status, Work<T> task, Consumer<T> done, Runnable retry) {
        pane(R.string.account_error_title);
        text(activity.getString(status), 18, false);
        if (!commit) action(R.string.account_cancel, () -> dialog.dismiss()).requestFocus();
        submit(commit, task, done, retry);
    }

    private <T> void submit(boolean commit, Work<T> task, Consumer<T> done, Runnable retry) {
        int owner = ++generation;
        dialog.setCancelable(!commit);
        busyCommit = commit;
        work = TvAccounts.WORKER.submit(() -> {
            try {
                T result = task.run();
                post(owner, () -> done.accept(result));
            } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            catch (TvAccounts.Failure failure) {
                post(owner, () -> {
                    TvDiagnostics.record(TvDiagnostics.Event.ACCOUNT_ERROR);
                    error(message(failure.reason()), failure.reason() == TvAccounts.Failure.Reason.EXPIRED
                            ? R.string.account_new_code : R.string.account_retry, retry);
                });
            }
        });
    }

    private void post(int owner, Runnable deliver) {
        activity.runOnUiThread(() -> {
            if (!started || dialog == null || owner != generation || activity.isDestroyed() || activity.isFinishing()) return;
            busyCommit = false;
            work = null;
            dialog.setCancelable(true);
            deliver.run();
        });
    }

    private void retire() {
        generation++;
        if (work != null && !busyCommit) work.cancel(true);
        busyCommit = false;
        work = null;
    }

    private void error(int message, int button, Runnable retry) {
        pane(R.string.account_error_title);
        text(activity.getString(message), 18, false);
        View first = action(button, retry);
        action(R.string.account_back, this::reload);
        first.requestFocus();
    }

    private int message(TvAccounts.Failure.Reason reason) {
        return switch (reason) {
            case EXPIRED -> R.string.account_expired;
            case DECLINED -> R.string.account_declined;
            case OFFLINE -> R.string.account_offline;
            case RECONNECT -> R.string.account_reconnect;
            case NO_PROFILES -> R.string.account_no_profiles;
            case STORAGE -> R.string.account_storage;
            case SIGN_OUT_UNRECORDED -> R.string.account_sign_out_unrecorded;
            case CAPACITY -> R.string.account_capacity;
            case PROVIDER -> R.string.account_provider_error;
        };
    }

    private void pane(int title) {
        body.removeAllViews();
        if (dialog.getWindow() != null) dialog.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        text(activity.getString(title), 29, true);
    }

    private View action(int label, Runnable run) { return action(activity.getString(label), run); }

    private View action(String title, Runnable run) {
        TextView button = label(title, 18, true);
        button.setId(View.generateViewId());
        button.setPadding(dp(12), dp(8), dp(12), dp(8));
        button.setMinHeight(dp(42));
        button.setGravity(Gravity.CENTER_VERTICAL);
        button.setFocusable(true);
        button.setOnClickListener(unused -> run.run());
        button.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View view,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(view, info);
                info.setClassName("android.widget.Button");
            }
        });
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_focused}, shape(0xff3b4c33, ACCENT));
        background.addState(new int[]{android.R.attr.state_selected}, shape(0xff3b4c33, 0xff7c946d));
        background.addState(new int[0], shape(0xff2b3528, 0xff465342));
        button.setBackground(background);
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = dp(8);
        body.addView(button, layout);
        return button;
    }

    private TextView label(String value, int size, boolean bold) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(bold ? TEXT : MUTED);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private void text(String value, int size, boolean bold) { body.addView(label(value, size, bold)); }
    private GradientDrawable shape(int fill, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setStroke(dp(2), stroke);
        shape.setCornerRadius(dp(10));
        return shape;
    }
    private int dp(int value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }
}
