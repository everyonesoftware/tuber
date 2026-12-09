package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.StateListDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;
import java.util.List;
import java.util.function.Consumer;
import okhttp3.Call;

/** The Home search panel owns its own viewport so the recommendation shelves stay mounted. */
final class HomeSearchPanel {
    private final Activity activity;
    private final PhoneTheme theme;
    private final LinearLayout bar, content;
    private final View feed;
    private final NestedScrollView scroll;
    private final EditText field;
    private final ImageButton leading, clear, submit;
    private final VideoThumbnails thumbnails;
    private final PublicVideoSearch search = new PublicVideoSearch();
    private final VideoPublicationDates dates;
    private final Consumer<YouTubeAuth.Video> playVideo;
    private final Runnable restoreBrowse;
    private YouTubeAuth.Identity owner;
    private Call pending;
    private View playedCard;
    private boolean active, visible, composing, resetting;

    HomeSearchPanel(Activity activity, PhoneTheme theme, VideoPublicationDates dates, Consumer<YouTubeAuth.Video> playVideo,
                    Runnable restoreBrowse) {
        this.activity = activity;
        this.theme = theme;
        this.dates = dates;
        this.playVideo = playVideo;
        this.restoreBrowse = restoreBrowse;
        bar = activity.findViewById(R.id.home_search_bar);
        feed = activity.findViewById(R.id.account_refresh);
        scroll = activity.findViewById(R.id.home_search_scroll);
        content = activity.findViewById(R.id.home_search_results);
        thumbnails = new VideoThumbnails(scroll, R.id.image_binding);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams spacing = (LinearLayout.LayoutParams) bar.getLayoutParams();
        spacing.topMargin = dp(8);
        spacing.bottomMargin = dp(8);
        theme.bind(bar, p -> bar.setBackground(PhoneTheme.shape(bar, p.surface,
                fieldFocused() ? p.accent : p.border, fieldFocused() ? 2 : 1)));
        leading = icon("homeSearchOpen", R.drawable.ic_history_search, R.string.home_search, false, () -> {
            if (active) close(true);
            else edit();
        });
        field = new EditText(activity);
        field.setTag("homeSearch");
        field.setHint(R.string.home_search);
        field.setTextSize(16);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setSaveEnabled(false);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(PublicVideoSearch.MAX_QUERY + 1)});
        field.setBackground(null);
        field.setPaddingRelative(dp(2), 0, dp(2), 0);
        theme.bind(field, p -> {
            field.setTextColor(p.text);
            field.setHintTextColor(p.muted);
            field.setHighlightColor(p.selected);
        });
        bar.addView(field, new LinearLayout.LayoutParams(0, dp(48), 1));
        clear = icon("homeSearchClear", R.drawable.player_close, R.string.home_search_clear, false, () -> {
            field.setText("");
            edit();
        });
        submit = icon("homeSearchSubmit", R.drawable.ic_home_search_submit, R.string.home_search_submit, true, this::submit);
        field.setOnFocusChangeListener((v, focused) -> {
            theme.applyTo(bar);
            ViewCompat.requestApplyInsets(activity.findViewById(R.id.root));
            if (focused && !active && !resetting && available()) compose();
        });
        field.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH && (event == null || event.getKeyCode() != KeyEvent.KEYCODE_ENTER)) return false;
            if (event == null || event.getAction() == KeyEvent.ACTION_UP) submit();
            return true;
        });
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence source, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence source, int start, int before, int count) {
                if (!resetting && available()) compose();
            }
            @Override public void afterTextChanged(Editable value) { }
        });
        updateBar();
        theme.applyTo(bar);
    }

    boolean fieldFocused() { return field != null && field.hasFocus(); }
    private int dp(int value) { return PhoneTheme.dp(bar, value); }
    private boolean available() { return owner != null && visible && bar.isShown(); }
    boolean active() { return active; }

    void setOwner(YouTubeAuth.Identity next) {
        if (owner == next) return;
        owner = next;
        close(false);
        thumbnails.clearCache();
        bar.setVisibility(next == null ? View.GONE : View.VISIBLE);
    }

    void setVisible(boolean next) {
        if (visible == next) return;
        visible = next;
        thumbnails.setActive(visible && active);
        if (visible && playedCard != null) {
            View card = playedCard;
            playedCard = null;
            if (!card.isInTouchMode() && card.isShown()) card.requestFocus();
        }
    }

    boolean close(boolean restoreFocus) {
        boolean wasActive = active;
        retire();
        active = false;
        composing = false;
        playedCard = null;
        boolean wasFocused = bar.hasFocus() || scroll.hasFocus();
        if (wasFocused) hideKeyboard();
        resetting = true;
        field.setText("");
        if (wasFocused) {
            if (!restoreFocus || !leading.requestFocus()) {
                View focus = bar.findFocus();
                if (focus != null) focus.clearFocus();
            }
        }
        content.removeAllViews();
        updateBar();
        resetting = false;
        if (wasActive && owner != null) restoreBrowse.run();
        return wasActive;
    }

    private ImageButton icon(String tag, int drawable, int label, boolean accent, Runnable action) {
        var button = new ImageButton(activity);
        button.setTag(tag);
        button.setImageResource(drawable);
        button.setContentDescription(activity.getText(label));
        button.setTooltipText(activity.getText(label));
        button.setPadding(dp(12), dp(12), dp(12), dp(12));
        button.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        theme.bind(button, p -> {
            button.setImageTintList(ColorStateList.valueOf(accent ? p.accent : p.muted));
            var background = new StateListDrawable();
            background.addState(new int[]{android.R.attr.state_focused}, PhoneTheme.shape(button, p.selected, p.accent, 2));
            background.addState(new int[]{android.R.attr.state_pressed}, PhoneTheme.shape(button, p.selected, p.selected, 0));
            background.addState(new int[0], PhoneTheme.shape(button, 0, 0, 0));
            button.setBackground(background);
        });
        button.setOnClickListener(v -> action.run());
        bar.addView(button, new LinearLayout.LayoutParams(dp(48), dp(48)));
        return button;
    }

    private void compose() {
        active = true;
        updateBar();
        if (composing) return;
        retire();
        composing = true;
        playedCard = null;
        replaceBody();
        heading(activity.getText(R.string.home_search));
        message(R.string.home_search_hint);
    }

    private void edit() {
        if (!available()) return;
        compose();
        field.requestFocus();
        activity.getSystemService(InputMethodManager.class).showSoftInput(field, InputMethodManager.SHOW_IMPLICIT);
    }

    private void submit() {
        if (!available()) return;
        String query = PublicVideoSearch.normalize(field.getText().toString());
        if (query.isEmpty()) return;
        active = true;
        composing = false;
        retire();
        hideKeyboard();
        if (field.hasFocus()) {
            leading.requestFocus();
            if (field.hasFocus()) field.clearFocus();
        }
        updateBar();
        replaceBody();
        if (!PublicVideoSearch.accepts(query)) {
            message(query.length() > PublicVideoSearch.MAX_QUERY ? R.string.home_search_limit : R.string.home_search_keywords);
            return;
        }
        message(R.string.home_search_loading);
        pending = search.search(query, (call, videos) -> {
            if (pending != call) return;
            pending = null;
            replaceBody();
            if (videos == null) {
                message(R.string.home_search_error);
                var retry = new Button(activity);
                retry.setTag("homeSearchRetry");
                retry.setText(R.string.auth_retry);
                retry.setAllCaps(false);
                retry.setMinHeight(dp(48));
                theme.bind(retry, p -> PhoneTheme.styleAction(retry, p, false));
                retry.setOnClickListener(v -> submit());
                content.addView(retry, new LinearLayout.LayoutParams(-2, -2));
            } else showResults(query, videos);
            theme.applyTo(content);
        });
    }

    private void showResults(String query, List<PublicVideoSearch.Result> videos) {
        heading(activity.getString(R.string.home_search_results, query));
        if (videos.isEmpty()) message(R.string.home_search_empty);
        for (var result : videos) {
            var video = result.video();
            var card = new BrowseVideoCard(activity, theme, thumbnails, dates, video, true, false, result.duration());
            card.setTag("homeSearchVideo:" + video.videoId());
            card.setOnClickListener(v -> {
                if (!available() || !active || card.getParent() != content || !card.isShown()) return;
                playedCard = card;
                playVideo.accept(video);
            });
            content.addView(card, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private void retire() {
        Call obsolete = pending;
        pending = null;
        if (obsolete != null) obsolete.cancel();
    }

    private void hideKeyboard() {
        activity.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(field.getWindowToken(), 0);
    }

    private void updateBar() {
        leading.setImageResource(active ? R.drawable.ic_home_search_back : R.drawable.ic_history_search);
        CharSequence label = activity.getText(active ? R.string.home_search_back : R.string.home_search);
        leading.setContentDescription(label);
        leading.setTooltipText(label);
        leading.setTag(active ? "homeSearchBack" : "homeSearchOpen");
        clear.setVisibility(active && field.length() > 0 ? View.VISIBLE : View.GONE);
        submit.setVisibility(active && field.length() > 0 ? View.VISIBLE : View.GONE);
        feed.setVisibility(active ? View.INVISIBLE : View.VISIBLE);
        scroll.setVisibility(active ? View.VISIBLE : View.GONE);
        thumbnails.setActive(active && visible);
    }

    private void replaceBody() {
        content.removeAllViews();
        scroll.scrollTo(0, 0);
    }

    private void heading(CharSequence title) {
        TextView heading = label(title, 20, true);
        ViewCompat.setAccessibilityHeading(heading, true);
        heading.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    }

    private void message(int text) {
        label(activity.getText(text), 15, false).setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    }

    private TextView label(CharSequence text, int size, boolean title) {
        var label = new TextView(activity);
        label.setText(text);
        label.setTextSize(size);
        if (title) label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        theme.bind(label, p -> label.setTextColor(title ? p.text : p.muted));
        theme.applyTo(label);
        var params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(8);
        content.addView(label, params);
        return label;
    }
}
