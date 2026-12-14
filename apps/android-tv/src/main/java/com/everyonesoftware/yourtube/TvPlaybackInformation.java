package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Build;
import android.util.Patterns;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.everyonesoftware.tuber.tv.R;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.FormatStyle;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Native read-only presentation of the current card and the current resolver attempt. */
final class TvPlaybackInformation {
    private static final Pattern EXPLICIT_LINK = Pattern.compile(
            "(?i)(?:[a-z][a-z0-9+.-]{0,31}://|(?<![:/])//|\\b(?:mailto|tel|sms|data|intent|javascript|magnet):|\\bwww\\.)"
                    + "[^\\s\\p{Z}\\p{Cc}<>\"']+");

    private final AlertDialog dialog;
    private final ScrollView viewport;

    TvPlaybackInformation(Activity host, String title, String channel, String age, String date, String description) {
        viewport = new ScrollView(host);
        viewport.setFocusableInTouchMode(true);
        viewport.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        viewport.setVerticalScrollBarEnabled(true);
        viewport.setScrollbarFadingEnabled(false);
        var content = new LinearLayout(host);
        content.setOrientation(LinearLayout.VERTICAL);
        int inset = Math.round(host.getResources().getDisplayMetrics().density * 24);
        content.setPaddingRelative(inset, inset / 2, inset, inset / 2);
        viewport.addView(content);

        String omitted = Matcher.quoteReplacement(host.getString(R.string.tv_playback_link_omitted));
        addText(content, plainText(title, omitted), 22, true, 0);
        addText(content, plainText(channel, omitted), 17, false, 0);
        addText(content, plainText(age, omitted), 16, false, 0);
        addText(content, publicationDate(host, date), 16, false, 0);
        addText(content, host.getString(R.string.tv_playback_description), 19, true, inset / 2);
        String body = plainText(description, omitted);
        addText(content, body == null ? host.getString(R.string.tv_playback_no_description) : body, 17, false, 0);

        dialog = new AlertDialog.Builder(host).setTitle(R.string.tv_playback_information)
                .setView(viewport).setPositiveButton(R.string.tv_playback_information_close, null).create();
    }

    AlertDialog dialog() { return dialog; }
    void focus() { viewport.requestFocus(); }

    private static String plainText(String text, String omitted) {
        if (text == null || text.trim().isEmpty()) return null;
        // Suppress the complete target rather than making it a link or displaying its query/signature.
        String withoutExplicitLinks = EXPLICIT_LINK.matcher(text).replaceAll(omitted);
        return Patterns.WEB_URL.matcher(withoutExplicitLinks).replaceAll(omitted);
    }

    private static String publicationDate(Activity host, String value) {
        if (value == null) return null;
        try {
            var date = LocalDate.parse(value);
            if (date.isAfter(LocalDate.now())) return null;
            var locale = host.getResources().getConfiguration().getLocales().get(0);
            return host.getString(R.string.tv_playback_published_date,
                    date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale)));
        } catch (DateTimeParseException invalid) {
            return null;
        }
    }

    private static void addText(LinearLayout content, String text, int size, boolean heading, int top) {
        if (text == null) return;
        var row = new TextView(content.getContext());
        row.setAutoLinkMask(0);
        row.setLinksClickable(false);
        row.setText(text);
        row.setTextSize(size);
        if (heading && Build.VERSION.SDK_INT >= 28) row.setAccessibilityHeading(true);
        var layout = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        layout.topMargin = top;
        content.addView(row, layout);
    }
}
