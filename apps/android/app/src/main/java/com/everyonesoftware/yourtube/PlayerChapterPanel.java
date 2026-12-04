package com.everyonesoftware.yourtube;

import android.content.Context;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;
import androidx.media3.common.util.UnstableApi;
import java.util.Collections;
import java.util.List;
import java.util.function.LongConsumer;

/** A nonmodal list under the fixed video and transport, independent of the player lifetime. */
@UnstableApi
public final class PlayerChapterPanel extends LinearLayout {
    private final TextView heading;
    private final Button close;
    private final NestedScrollView scroll;
    private final LinearLayout rows;
    private List<VideoChapters.Chapter> chapters = Collections.emptyList();
    private VideoChapters.Chapter current;
    private PhoneTheme theme;
    private LongConsumer seek;

    public PlayerChapterPanel(Context context, AttributeSet attrs) {
        super(context, attrs);
        setOrientation(VERTICAL);
        setTag("chapterPanel");
        var header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        heading = new TextView(context);
        heading.setText(R.string.player_chapters);
        heading.setTextSize(18);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        heading.setPadding(dp(12), 0, 0, 0);
        ViewCompat.setAccessibilityHeading(heading, true);
        header.addView(heading, new LayoutParams(0, -2, 1));
        close = new Button(context);
        close.setAllCaps(false);
        close.setText(R.string.nav_close_icon);
        close.setContentDescription(context.getText(R.string.player_close_chapters));
        close.setTooltipText(close.getContentDescription());
        close.setTag("closeChapters");
        close.setPadding(0, 0, 0, 0);
        header.addView(close, new LayoutParams(dp(48), dp(48)));
        addView(header, new LayoutParams(-1, -2));
        scroll = new NestedScrollView(context);
        scroll.setTag("chapterScroll");
        rows = new LinearLayout(context);
        rows.setOrientation(VERTICAL);
        rows.setPadding(dp(6), dp(4), dp(6), dp(4));
        scroll.addView(rows, new NestedScrollView.LayoutParams(-1, -2));
        addView(scroll, new LayoutParams(-1, 0, 1));
    }

    void bind(PhoneTheme theme, LongConsumer seek, Runnable onClose) {
        this.theme = theme;
        this.seek = seek;
        close.setOnClickListener(view -> onClose.run());
        theme.bind(this, p -> setBackground(PhoneTheme.shape(this, p.surface, p.border, 1)));
        theme.bind(heading, p -> heading.setTextColor(p.text));
        theme.bind(close, p -> PhoneTheme.styleAction(close, p, false));
    }

    void setChapters(List<VideoChapters.Chapter> next) {
        if (chapters.equals(next)) return;
        chapters = next;
        current = null;
        rows.removeAllViews();
        for (int index = 0; index < chapters.size(); index++) {
            var chapter = chapters.get(index);
            var row = new Button(getContext());
            row.setTag("chapterRow:" + index);
            row.setAllCaps(false);
            row.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            row.setMinHeight(dp(52));
            row.setPadding(dp(10), dp(6), dp(10), dp(6));
            row.setText(getContext().getString(R.string.player_chapter_row, PlayerOverlay.format(chapter.startMs()), chapter.title()));
            theme.bind(row, p -> {
                row.setTextColor(row.isSelected() ? p.accent : p.text);
                row.setBackground(row.isSelected() ? PhoneTheme.shape(row, p.selected, p.accent, 1)
                        : PhoneTheme.actionBackground(row, p, false, false));
                row.setPadding(dp(10), dp(6), dp(10), dp(6));
            });
            row.setOnClickListener(view -> seek.accept(chapter.startMs()));
            rows.addView(row, new LayoutParams(-1, -2));
        }
    }

    void setCurrent(VideoChapters.Chapter next) {
        if (java.util.Objects.equals(current, next)) return;
        current = next;
        for (int index = 0; index < rows.getChildCount(); index++) {
            var row = rows.getChildAt(index);
            boolean selected = chapters.get(index).equals(next);
            row.setSelected(selected);
            ViewCompat.setStateDescription(row, selected ? getContext().getText(R.string.player_current_chapter) : null);
            theme.applyTo(row);
        }
    }

    void revealCurrent() {
        post(() -> {
            if (!isShown()) return;
            int index = chapters.indexOf(current);
            if (index >= 0) {
                View row = rows.getChildAt(index);
                scroll.scrollTo(0, row.getTop());
            }
            if (!isInTouchMode()) close.requestFocus();
        });
    }

    private int dp(int value) { return PhoneTheme.dp(this, value); }
}
