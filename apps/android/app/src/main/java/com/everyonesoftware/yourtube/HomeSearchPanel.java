package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.graphics.Typeface;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.core.view.OneShotPreDrawListener;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;
import java.util.List;
import java.util.function.Consumer;
import okhttp3.Call;

/** The Home search panel owns its own viewport so the recommendation shelves stay mounted. */
final class HomeSearchPanel {
    private final Activity activity;
    private final PhoneTheme theme;
    private final LinearLayout content;
    private final View feed;
    private final View launcher;
    private final NestedScrollView scroll, browseScroll;
    private final BrowseSearchField entry;
    private final EditText field;
    private final ImageButton submit;
    private final VideoThumbnails thumbnails;
    private final PublicVideoSearch search = new PublicVideoSearch();
    private final VideoPublicationDates dates;
    private final Consumer<YouTubeAuth.Video> playVideo;
    private final java.util.function.BiConsumer<View, YouTubeAuth.Video> openChannelActions;
    private final Runnable browseChanged;
    private YouTubeAuth.Identity owner;
    private Call pending;
    private View playedCard;
    private boolean active, visible, showingResults;
    private int browseOffset;

    HomeSearchPanel(Activity activity, PhoneTheme theme, VideoPublicationDates dates, Consumer<YouTubeAuth.Video> playVideo,
                    View launcher, Runnable browseChanged, java.util.function.BiConsumer<View, YouTubeAuth.Video> openChannelActions) {
        this.activity = activity;
        this.theme = theme;
        this.dates = dates;
        this.playVideo = playVideo;
        this.openChannelActions = openChannelActions;
        this.launcher = launcher;
        this.browseChanged = browseChanged;
        feed = activity.findViewById(R.id.account_refresh);
        browseScroll = activity.findViewById(R.id.account_scroll);
        scroll = activity.findViewById(R.id.home_search_scroll);
        content = activity.findViewById(R.id.home_search_results);
        thumbnails = new VideoThumbnails(scroll, R.id.image_binding);
        entry = new BrowseSearchField(activity, theme, R.id.home_search_bar, "homeSearch", R.string.home_search,
                PublicVideoSearch.MAX_QUERY + 1, EditorInfo.IME_ACTION_SEARCH);
        field = entry.input;
        submit = entry.addAction(theme, "homeSearchSubmit", R.drawable.ic_home_search_submit, R.string.home_search_submit, this::submit);
        field.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH && (event == null || event.getKeyCode() != KeyEvent.KEYCODE_ENTER)) return false;
            if (event == null || event.getAction() == KeyEvent.ACTION_UP) submit();
            return true;
        });
        entry.onChange(text -> {
            if (!active) return;
            if (showingResults) {
                retire();
                showingResults = false;
                playedCard = null;
                replaceBody();
                browseChanged.run();
            }
            updateBar();
        });
        updateBar();
    }

    boolean fieldFocused() { return field.hasFocus(); }
    private int dp(int value) { return PhoneTheme.dp(field, value); }
    boolean available() { return owner != null && visible; }
    boolean active() { return active; }

    void setOwner(YouTubeAuth.Identity next) {
        if (owner == next) return;
        owner = next;
        close(false);
        thumbnails.clearCache();
    }

    void setVisible(boolean next) {
        if (visible == next) return;
        visible = next;
        thumbnails.setActive(visible && showingResults);
        if (visible && playedCard != null) {
            View card = playedCard;
            playedCard = null;
            if (!card.isInTouchMode() && card.isShown()) card.requestFocus();
        }
    }

    boolean close(boolean restoreFocus) {
        if (!active) return false;
        retire();
        active = false;
        showingResults = false;
        playedCard = null;
        if (restoreFocus || field.hasFocus()) entry.hideKeyboard();
        if (restoreFocus) launcher.requestFocus();
        field.clearFocus();
        field.setText("");
        content.removeAllViews();
        updateBar();
        if (restoreFocus) {
            var savedOwner = owner;
            int offset = browseOffset;
            OneShotPreDrawListener.add(browseScroll, () -> {
                if (owner == savedOwner && visible && !active) browseScroll.scrollTo(0, offset);
                browseChanged.run();
            });
        }
        return true;
    }

    void open() {
        if (!available() || active) return;
        browseOffset = browseScroll.getScrollY();
        active = true;
        updateBar();
        entry.focus();
    }

    private void submit() {
        if (!available() || !active) return;
        String query = PublicVideoSearch.normalize(field.getText().toString());
        if (query.isEmpty()) return;
        showingResults = true;
        retire();
        entry.hideKeyboard();
        if (field.hasFocus()) {
            launcher.requestFocus();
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
            var card = new BrowseVideoCard(activity, theme, thumbnails, dates, video, true);
            card.setTag("homeSearchVideo:" + video.videoId());
            card.addSubscriptionOverflow(theme, video, anchor -> {
                if (available() && active && card.getParent() == content) openChannelActions.accept(anchor, video);
            });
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

    private void updateBar() {
        entry.show(active);
        submit.setEnabled(!PublicVideoSearch.normalize(field.getText().toString()).isEmpty());
        feed.setVisibility(showingResults ? View.INVISIBLE : View.VISIBLE);
        scroll.setVisibility(showingResults ? View.VISIBLE : View.GONE);
        thumbnails.setActive(showingResults && visible);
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
