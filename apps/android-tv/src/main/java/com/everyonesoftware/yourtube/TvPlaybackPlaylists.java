package com.everyonesoftware.yourtube;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import com.everyonesoftware.tuber.tv.R;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/** A lazy playlist picker owned by one player video and committed selection epoch. */
final class TvPlaybackPlaylists {
    private static final String NEW_ROW = "#new"; // Cannot collide with a validated provider playlist ID.
    private final Activity host;
    private final Button launcher;
    private final String video;
    private final TvAccounts accounts;
    private final TvAccounts.Selection selection;
    private final Runnable focusChanged;
    private final java.util.concurrent.ExecutorService network = Executors.newSingleThreadExecutor();
    // Keyed by the provider's validated ID, not the playlist name, row position or dialog instance.
    private final HashMap<String, Boolean> unconfirmed = new HashMap<>();
    private Picker current;
    private boolean available;
    // Only an admitted create can be pending. Its evidence belongs to this video visit, not a dialog.
    private VideoAccountClient.CreationWrite pendingCreation;

    TvPlaybackPlaylists(Activity host, Button launcher, String video, TvAccounts.Selection selection, Runnable focusChanged) {
        this.host = host;
        this.launcher = launcher;
        this.video = video;
        this.selection = selection;
        this.focusChanged = focusChanged;
        accounts = new TvAccounts(host);
        launcher.setVisibility(GONE);
    }

    void setAvailable(boolean available) {
        this.available = available;
        refreshAvailability();
    }

    void refreshAvailability() {
        int visibility = available && selection.isCurrent() && !host.isFinishing() ? VISIBLE : GONE;
        if (visibility != launcher.getVisibility()) {
            launcher.setVisibility(visibility);
            focusChanged.run();
        }
        if (visibility == GONE) close();
    }

    void show() {
        refreshAvailability();
        if (current != null || !launcher.isShown() || !launcher.hasWindowFocus()) return;
        var picker = new Picker();
        current = picker;
        picker.show();
        launcher.postDelayed(picker.checkSelection, 150);
        read(picker, null);
    }

    void close() {
        if (current != null) current.dismiss();
    }

    void destroy() {
        close();
        network.shutdownNow();
    }

    private boolean canAct(Picker picker) {
        return current == picker && !picker.busy && !picker.retired() && !host.isFinishing();
    }

    private void read(Picker picker, String focusId) {
        if (!canAct(picker)) return;
        picker.begin(focusId, R.string.tv_playlist_checking);
        dispatch(picker, (client, session, identity, retired) -> client.readPlaylists(session, identity, video, retired), rows -> {
            if (rows != null) {
                picker.rows = rows;
                for (var row : rows) {
                    Boolean wanted = unconfirmed.get(row.id());
                    if (wanted != null && wanted.equals(row.member())) picker.confirm(row.id(), wanted);
                }
            }
            picker.render(focusId, reconcileCreation(rows) ? R.string.tv_playlist_created
                    : rows == null ? R.string.tv_playlists_unavailable : 0);
        });
    }

    private void choose(Picker picker, VideoAccountClient.Playlist row) {
        if (!canAct(picker)) return;
        var id = row.id();
        if (row.member() == null || awaitingConfirmation(id)) {
            read(picker, id);
            return;
        }
        boolean wanted = !row.member();
        picker.removed.remove(id);
        var write = new VideoAccountClient.MutationWrite();
        picker.mutation = new Mutation(id, wanted, write);
        picker.begin(id, wanted ? R.string.tv_playlist_saving : R.string.tv_playlist_removing);
        dispatch(picker, (client, session, identity, retired) ->
                client.changeMembership(session, identity, video, id, wanted, retired, write), result -> {
            if (result != null) {
                if (result.confirmed()) picker.confirm(id, wanted);
                if (result.rows() != null) picker.rows = result.rows();
            }
            picker.render(id, result == null && !unconfirmed.containsKey(id) ? R.string.tv_playlists_unavailable : 0);
        });
    }

    private void submitCreate(Picker picker, String title, VideoAccountClient.Visibility visibility) {
        if (!canAct(picker) || picker.editor == null || pendingCreation != null) return;
        var write = new VideoAccountClient.CreationWrite(visibility);
        picker.mutation = new Mutation(NEW_ROW, false, write);
        picker.closeEditor();
        picker.busy = true;
        picker.render(null, R.string.tv_playlist_creating);
        dispatch(picker, (client, session, identity, retired) ->
                client.createPlaylist(session, identity, video, title, retired, write), result -> {
            var rows = result == null ? null : result.rows();
            if (rows != null) picker.rows = rows;
            picker.render(null, reconcileCreation(rows) ? R.string.tv_playlist_created : R.string.tv_playlists_unavailable);
        });
    }

    private boolean reconcileCreation(List<VideoAccountClient.Playlist> rows) {
        if (pendingCreation == null || !pendingCreation.confirmedBy(rows)) return false;
        pendingCreation = null;
        return true;
    }

    private boolean awaitingConfirmation(String id) {
        return unconfirmed.containsKey(id) || pendingCreation != null && pendingCreation.targets(id);
    }

    private <T> void dispatch(Picker picker, TvPlaylistAccount.Operation<T> operation, Consumer<T> done) {
        TvAccounts.WORKER.execute(() -> {
            if (picker.retired()) return;
            try {
                var account = accounts.prepareRead(selection, picker::retired);
                if (account == null) { deliver(picker, null, null, done); return; }
                if (picker.retired()) return;
                network.execute(() -> {
                    T result = null;
                    try { result = account.playbackPlaylist(picker::retired, operation); }
                    catch (TvAccounts.Failure ignored) { /* Fixed unavailable/unconfirmed messages only. */ }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    deliver(picker, account, result, done);
                });
            } catch (TvAccounts.Failure ignored) {
                deliver(picker, null, null, done);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                deliver(picker, null, null, done);
            } catch (RejectedExecutionException closed) {
                // The Activity retired while account preparation was pending.
            }
        });
    }

    private <T> void deliver(Picker picker, TvAccounts.AccountRead account, T result, Consumer<T> done) {
        host.runOnUiThread(() -> {
            if (current != picker || picker.closed) return;
            if (picker.retired() || host.isFinishing() || account != null && !account.isCurrent()) {
                picker.dismiss();
                refreshAvailability();
                return;
            }
            picker.busy = false;
            picker.settleWrite();
            done.accept(result);
        });
    }

    private record Mutation(String id, boolean wanted, VideoAccountClient.MutationWrite write) { }

    private record Item(String label, Runnable action) {
        @Override public String toString() { return label; }
    }

    private final class Picker extends AlertDialog {
        private final LinearLayout body;
        private final ListView list;
        private final TextView status;
        private TvPlaylistEditor editor;
        private Object draft;
        private final HashSet<String> removed = new HashSet<>();
        private final Runnable checkSelection = this::checkSelection;
        private List<VideoAccountClient.Playlist> rows;
        private Mutation mutation;
        private volatile boolean closed;
        private boolean busy;
        private int progress;

        Picker() {
            super(host);
            setTitle(R.string.tv_save_to_playlist);
            body = new LinearLayout(getContext());
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(dp(16), 0, dp(16), dp(12));
            status = new TextView(getContext());
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            body.addView(status);
            list = new ListView(getContext());
            list.setFocusable(true);
            body.addView(list, new LinearLayout.LayoutParams(-1, -2));
            setView(body);
        }

        void openEditor() {
            if (!canAct(this) || editor != null || pendingCreation != null) return;
            setTitle(R.string.tv_playlist_new);
            list.setVisibility(GONE);
            status.setVisibility(GONE);
            Object owner = new Object();
            draft = owner;
            editor = new TvPlaylistEditor(getContext(), (title, visibility) -> {
                if (draft == owner) submitCreate(this, title, visibility);
            }, () -> {
                if (draft != owner || !canAct(this)) return;
                closeEditor();
                render(NEW_ROW, 0);
            });
            body.addView(editor);
            var window = getWindow();
            if (window != null) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
                window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                        | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            }
            editor.name.requestFocus();
        }

        void closeEditor() {
            if (editor == null) return;
            draft = null;
            var ime = host.getSystemService(InputMethodManager.class);
            if (ime != null) ime.hideSoftInputFromWindow(editor.getWindowToken(), 0);
            body.removeView(editor);
            editor = null;
            var window = getWindow();
            if (window != null) window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
            setTitle(R.string.tv_save_to_playlist);
            list.setVisibility(VISIBLE);
        }

        void confirm(String id, boolean wanted) {
            unconfirmed.remove(id);
            if (!wanted) removed.add(id);
        }

        void begin(String id, int progress) {
            busy = true;
            this.progress = progress;
            render(id, R.string.tv_playlists_loading);
        }

        void render(String focusId, int message) {
            if (!busy && pendingCreation != null) message = R.string.tv_playlist_create_unconfirmed;
            else if (!busy && message == 0 && !unconfirmed.isEmpty()) message = R.string.tv_playlist_unconfirmed;
            else if (!busy && message == 0 && rows != null && rows.isEmpty()) message = R.string.tv_playlists_empty;
            status.setVisibility(message == 0 ? GONE : VISIBLE);
            if (message != 0) status.setText(message);
            var items = new ArrayList<Item>();
            int toFocus = 0;
            if (rows != null) for (var row : rows) {
                boolean focused = row.id().equals(focusId);
                if (focused) toFocus = items.size();
                int detail = busy && focused ? progress : awaitingConfirmation(row.id()) ? R.string.tv_playlist_pending
                        : row.member() == null ? R.string.tv_playlist_unknown : row.member() ? R.string.tv_playlist_saved
                        : removed.contains(row.id()) ? R.string.tv_playlist_removed : R.string.tv_playlist_not_saved;
                items.add(new Item(host.getString(R.string.tv_playlist_row, row.title(), host.getString(detail)),
                        () -> choose(this, row)));
            }
            if (!busy && (rows == null || message == R.string.tv_playlists_unavailable || pendingCreation != null || !unconfirmed.isEmpty())) {
                items.add(new Item(host.getString(R.string.tv_playlist_check_again), () -> read(this, focusId)));
            }
            if (!busy && rows != null && pendingCreation == null) {
                if (NEW_ROW.equals(focusId)) toFocus = items.size();
                items.add(new Item(host.getString(R.string.tv_playlist_new), this::openEditor));
            }
            items.add(new Item(host.getString(R.string.tv_playlist_close), this::dismiss));
            var adapter = new ArrayAdapter<>(getContext(), android.R.layout.simple_list_item_1, items);
            list.setAdapter(adapter);
            list.setOnItemClickListener((parent, view, index, id) -> {
                if (parent.getAdapter() == adapter && list.hasWindowFocus() && !retired()) items.get(index).action().run();
            });
            list.getLayoutParams().height = Math.min(dp(items.size() * 52), dp(Math.max(105, host.getResources().getConfiguration().screenHeightDp / 2)));
            list.requestLayout();
            list.requestFocus();
            list.setSelection(toFocus);
        }

        private int dp(int value) {
            return Math.round(value * host.getResources().getDisplayMetrics().density);
        }

        private boolean retired() { return closed || !selection.isCurrent(); }

        private void settleWrite() {
            var owned = mutation;
            mutation = null;
            // Only this picker can mark its target unknown, and only once the gate admits the write.
            if (owned == null || !owned.write().retire()) return;
            if (owned.write() instanceof VideoAccountClient.CreationWrite create) pendingCreation = create;
            else unconfirmed.put(owned.id(), owned.wanted());
        }

        private void checkSelection() {
            if (closed) return;
            if (retired()) refreshAvailability();
            else launcher.postDelayed(checkSelection, 150);
        }

        @Override public void dismiss() {
            if (closed) return;
            if (current == this) settleWrite();
            closed = true; // Revoke permission before the dialog detaches or calls a dismissal listener.
            launcher.removeCallbacks(checkSelection);
            if (current == this) current = null;
            closeEditor();
            super.dismiss();
            if (launcher.isShown() && selection.isCurrent() && !host.isFinishing()) launcher.requestFocus();
        }
    }
}
