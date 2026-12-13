package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.content.Context;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.everyonesoftware.tuber.tv.R;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import okhttp3.Call;

/** One remote-first search visit. The phone owns the shared public transport and parser. */
public final class TvSearchPanel {
    private final Activity host;
    private final PublicVideoSearch client = new PublicVideoSearch();
    private final VideoThumbnails thumbnails;
    private final EditText editor;
    private final TextView submit, status;
    private final LinearLayout results;
    private final BiFunction<Integer, Runnable, TextView> button;
    private final List<View> choices = new ArrayList<>();
    private View back;
    private int railId, headerId;
    private Call pending;

    public TvSearchPanel(Activity host, LinearLayout parent, BiFunction<Integer, Runnable, TextView> button) {
        this.host = host;
        this.button = button;
        thumbnails = new VideoThumbnails(parent, R.id.image_binding);
        editor = new EditText(host) {
            @Override public boolean onKeyDown(int code, KeyEvent event) {
                // A single-line editor can consume vertical arrows as caret movement once typed.
                int target = switch (code) {
                    case KeyEvent.KEYCODE_DPAD_UP -> getNextFocusUpId();
                    case KeyEvent.KEYCODE_DPAD_DOWN -> getNextFocusDownId();
                    default -> View.NO_ID;
                };
                if (target != View.NO_ID) {
                    View next = getRootView().findViewById(target);
                    if (next != null && next.requestFocus()) return true;
                }
                return super.onKeyDown(code, event);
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
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            submitSearch();
            return true;
        });
        parent.addView(editor, new LinearLayout.LayoutParams(-1, dp(50)));
        submit = button.apply(R.string.submit_search, this::submitSearch);
        parent.addView(submit, new LinearLayout.LayoutParams(-2, dp(44)));
        status = new TextView(host);
        status.setTextSize(17);
        status.setVisibility(View.GONE);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        parent.addView(status);
        results = new LinearLayout(host);
        results.setOrientation(LinearLayout.VERTICAL);
        parent.addView(results);
        editor.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { reset(); }
            @Override public void afterTextChanged(android.text.Editable s) { }
        });
    }

    public View entry() { return editor; }

    public void wireFocus(int railId, int headerId, View back) {
        this.railId = railId;
        this.headerId = headerId;
        this.back = back;
        wireFocus();
    }

    private void wireFocus() {
        if (back == null) return;
        var chain = new ArrayList<View>(choices.size() + 3);
        chain.add(editor);
        chain.add(submit);
        chain.addAll(choices);
        chain.add(back);
        for (int i = 0; i < chain.size(); i++) {
            View item = chain.get(i);
            item.setNextFocusUpId(i == 0 ? headerId : chain.get(i - 1).getId());
            item.setNextFocusDownId(i + 1 == chain.size() ? item.getId() : chain.get(i + 1).getId());
            item.setNextFocusLeftId(railId);
            item.setNextFocusRightId(item.getId());
        }
    }

    public void clear() {
        if (editor.length() != 0) editor.setText("");
        else reset();
    }

    public void close() {
        reset();
        hideKeyboard();
        thumbnails.setActive(false);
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
        if (results.hasFocus()) submit.requestFocus();
        choices.clear();
        results.removeAllViews();
        status.setVisibility(View.GONE);
        wireFocus();
    }

    private void submitSearch() {
        String query = PublicVideoSearch.normalize(editor.getText().toString());
        hideKeyboard();
        reset();
        submit.requestFocus();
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
            showStatus(R.string.search_failed);
            var retry = button.apply(R.string.retry_search, this::submitSearch);
            choices.add(retry);
            results.addView(retry, new LinearLayout.LayoutParams(-2, dp(44)));
            if (submit.hasFocus()) retry.requestFocus();
        } else if (rows.isEmpty()) {
            showStatus(R.string.search_empty);
        } else {
            status.setVisibility(View.GONE);
            for (var item : rows) addResult(item.video());
        }
        wireFocus();
    }

    private void addResult(YouTubeAuth.Video video) {
        LinearLayout row = new LinearLayout(host);
        row.setGravity(Gravity.CENTER_VERTICAL);
        var image = new ImageView(host);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(image, new LinearLayout.LayoutParams(dp(112), dp(63)));
        thumbnails.bind(image, video.videoId());
        var open = button.apply(R.string.playback_open, () -> TvPlaybackActivity.open(host, video));
        var metadata = new ArrayList<String>();
        for (String part : new String[]{video.channel(), video.publishedAge(), video.duration()}) {
            if (part != null && !part.isBlank()) metadata.add(part);
        }
        open.setText(metadata.isEmpty() ? video.title() : video.title() + "\n" + String.join(" · ", metadata));
        metadata.add(0, video.title());
        open.setContentDescription(String.join(", ", metadata));
        open.setMaxLines(3);
        open.setEllipsize(android.text.TextUtils.TruncateAt.END);
        var action = new LinearLayout.LayoutParams(0, -1, 1);
        action.leftMargin = dp(8);
        row.addView(open, action);
        var layout = new LinearLayout.LayoutParams(-1, dp(68));
        layout.topMargin = dp(6);
        results.addView(row, layout);
        choices.add(open);
    }

    private void showStatus(int message) {
        status.setText(message);
        status.setVisibility(View.VISIBLE);
    }

    private int dp(int value) { return Math.round(host.getResources().getDisplayMetrics().density * value); }
}
