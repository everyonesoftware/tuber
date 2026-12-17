package com.everyonesoftware.yourtube;

import com.everyonesoftware.tuber.tv.TvDiagnostics;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.text.InputFilter;
import android.text.TextWatcher;

import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.everyonesoftware.tuber.tv.R;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import okhttp3.Call;

/** Activity-scoped public search with a fixed editor above the results viewport. */
public final class TvSearchPanel {
    private static final int COLUMNS = 3;
    private final Activity host;
    private final PublicVideoSearch client = new PublicVideoSearch();
    private final VideoThumbnails thumbnails;
    private final TvVideoCard.Publications publications;
    private final EditText editor;
    private final TextView status;
    private final LinearLayout page;
    private final ScrollView viewport;
    private final LinearLayout results;
    private final BiFunction<Integer, Runnable, TextView> button;
    private final List<View> choices = new ArrayList<>();
    private View lastResult;
    private int railId = View.NO_ID;
    private Call pending;

    public TvSearchPanel(Activity host, FrameLayout parent, BiFunction<Integer, Runnable, TextView> button,
                         TvVideoCard.Publications publications, Consumer<EditText> styleSearch) {
        this.host = host;
        this.button = button;
        this.publications = publications;
        page = new LinearLayout(host);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(23), dp(2), dp(5), dp(4));
        parent.addView(page, new FrameLayout.LayoutParams(-1, -1));
        thumbnails = new VideoThumbnails(page, R.id.image_binding);
        editor = new EditText(host) {
            @Override public boolean onKeyPreIme(int code, KeyEvent event) {
                // A dismissed TV keyboard can still have an input connection.
                if (Build.VERSION.SDK_INT >= 30 && event.getAction() == KeyEvent.ACTION_DOWN) {
                    var insets = getRootWindowInsets();
                    if (insets != null && !insets.isVisible(WindowInsets.Type.ime()) && moveFocus(code)) return true;
                }
                return super.onKeyPreIme(code, event);
            }

            @Override public boolean onKeyDown(int code, KeyEvent event) {
                return moveFocus(code) || super.onKeyDown(code, event);
            }

            private boolean moveFocus(int code) {
                // A single-line editor can consume vertical arrows as caret movement once typed.
                int target = switch (code) {
                    case KeyEvent.KEYCODE_DPAD_UP -> getNextFocusUpId();
                    case KeyEvent.KEYCODE_DPAD_DOWN -> getNextFocusDownId();
                    case KeyEvent.KEYCODE_DPAD_LEFT -> length() == 0 ? getNextFocusLeftId() : View.NO_ID;
                    default -> View.NO_ID;
                };
                if (target != View.NO_ID) {
                    View next = getRootView().findViewById(target);
                    if (next != null && next.requestFocus()) return true;
                }
                return false;
            }
        };
        editor.setId(View.generateViewId());
        editor.setSingleLine(true);
        editor.setTextSize(20);
        editor.setHint(R.string.search_videos);
        editor.setContentDescription(host.getText(R.string.search_videos));
        editor.setSaveEnabled(false);
        editor.setFilters(new InputFilter[]{new InputFilter.LengthFilter(PublicVideoSearch.MAX_QUERY)});
        editor.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        editor.setOnEditorActionListener((view, action, event) -> {
            if (event != null) {
                int keyCode = event.getKeyCode();
                if (keyCode != KeyEvent.KEYCODE_ENTER && keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER) return false;
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) submitSearch();
            } else {
                if (action != EditorInfo.IME_ACTION_SEARCH) return false;
                submitSearch();
            }
            return true;
        });
        styleSearch.accept(editor);
        page.addView(editor, new LinearLayout.LayoutParams(-1, dp(50)));
        status = new TextView(host);
        status.setTextSize(17);
        status.setVisibility(View.GONE);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        page.addView(status);
        viewport = new ScrollView(host);
        viewport.setFocusable(false);
        viewport.setVerticalScrollBarEnabled(false);
        var viewportSize = new LinearLayout.LayoutParams(-1, 0, 1);
        viewportSize.topMargin = dp(6);
        page.addView(viewport, viewportSize);
        results = new LinearLayout(host);
        results.setOrientation(LinearLayout.VERTICAL);
        viewport.addView(results, new FrameLayout.LayoutParams(-1, -2));
        editor.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { reset(); }
            @Override public void afterTextChanged(android.text.Editable s) { }
        });
    }

    public View entry() { return editor; }

    public View lastResult() { return lastResult; }

    public void show() {
        page.setVisibility(View.VISIBLE);
        thumbnails.setActive(true);
    }

    public void hide() {
        if (page.getVisibility() == View.GONE) return;
        hideKeyboard();
        page.setVisibility(View.GONE);
        thumbnails.setActive(false);
        // Keep settled results and their views, but retire work from an unfinished search.
        if (pending != null) clear();
    }

    public void wireFocus(int railId) {
        this.railId = railId;
        wireFocus();
    }

    private void wireFocus() {
        int entry = editor.getId();
        editor.setNextFocusUpId(entry);
        editor.setNextFocusDownId(choices.isEmpty() ? entry : choices.get(0).getId());
        editor.setNextFocusLeftId(railId);
        editor.setNextFocusRightId(entry);
        for (int i = 0; i < choices.size(); i++) {
            View item = choices.get(i);
            int col = i % COLUMNS;
            item.setNextFocusUpId(i < COLUMNS ? entry : choices.get(i - COLUMNS).getId());
            item.setNextFocusDownId(i + COLUMNS < choices.size() ? choices.get(i + COLUMNS).getId() : item.getId());
            item.setNextFocusLeftId(col == 0 ? railId : choices.get(i - 1).getId());
            item.setNextFocusRightId(col + 1 < COLUMNS && i + 1 < choices.size()
                    ? choices.get(i + 1).getId() : item.getId());
        }
    }

    public void clear() {
        if (editor.length() != 0) editor.setText("");
        else reset();
    }

    public void close() {
        hide();
        reset();
        thumbnails.clearCache();
    }

    private void hideKeyboard() {
        var keyboard = (InputMethodManager) host.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (editor.getWindowToken() != null && keyboard != null) {
            keyboard.hideSoftInputFromWindow(editor.getWindowToken(), 0);
        }
    }

    private void reset() {
        Call retired = pending;
        pending = null;
        if (retired != null) retired.cancel();
        if (results.hasFocus()) editor.requestFocus();
        lastResult = null;
        choices.clear();
        results.removeAllViews();
        viewport.scrollTo(0, 0);
        status.setVisibility(View.GONE);
        wireFocus();
    }

    private void submitSearch() {
        TvDiagnostics.record(TvDiagnostics.Event.SEARCH_SUBMIT);
        String query = PublicVideoSearch.normalize(editor.getText().toString());
        hideKeyboard();
        reset();

        if (!PublicVideoSearch.accepts(query)) {
            showStatus(R.string.search_invalid);
            return;
        }
        showStatus(R.string.search_loading);
        pending = client.search(query, this::complete);
    }

    private void complete(Call owner, List<PublicVideoSearch.Result> rows) {
        if (pending != owner) return;
        pending = null;
        if (rows == null) {
            TvDiagnostics.record(TvDiagnostics.Event.SEARCH_ERROR);
            showStatus(R.string.search_failed);
            var retry = button.apply(R.string.retry_search, this::submitSearch);
            choices.add(retry);
            results.addView(retry, new LinearLayout.LayoutParams(-2, dp(44)));

        } else if (rows.isEmpty()) {
            showStatus(R.string.search_empty);
        } else {
            status.setVisibility(View.GONE);
            for (var item : rows) addResult(item.video());
        }
        wireFocus();
    }

    private void addResult(YouTubeAuth.Video video) {
        var open = button.apply(R.string.playback_open, () -> TvPlaybackActivity.open(host, video));
        open.setOnFocusChangeListener((view, focused) -> {
            if (focused) lastResult = view;
        });
        var tile = new TvVideoCard(host, thumbnails, video, open, TvVideoCard.Layout.GRID, null);
        TvVideoCard.addGridTile(results, tile, choices.size(), COLUMNS);
        publications.bind(tile);
        choices.add(open);
    }

    private void showStatus(int message) {
        status.setText(message);
        status.setVisibility(View.VISIBLE);
    }

    private int dp(int value) { return Math.round(host.getResources().getDisplayMetrics().density * value); }
}
