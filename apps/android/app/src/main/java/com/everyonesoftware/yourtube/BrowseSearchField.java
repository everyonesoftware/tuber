package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.drawable.StateListDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import androidx.core.view.ViewCompat;
import java.util.function.Consumer;

/** In-memory, header-revealed field shared by public Home search and the local History filter. */
final class BrowseSearchField {
    final LinearLayout bar;
    final EditText input;
    private final ImageButton clear;
    private final InputMethodManager ime;

    BrowseSearchField(Activity activity, PhoneTheme theme, int barId, String tag, int hint, int limit, int imeAction) {
        bar = activity.findViewById(barId);
        ime = activity.getSystemService(InputMethodManager.class);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        var spacing = (LinearLayout.LayoutParams) bar.getLayoutParams();
        spacing.topMargin = dp(5);
        spacing.bottomMargin = dp(5);
        input = new EditText(activity);
        input.setTag(tag);
        input.setHint(hint);
        input.setTextSize(15);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(imeAction | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setSaveEnabled(false);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        input.setBackground(null);
        input.setPaddingRelative(dp(12), 0, 0, 0);
        theme.bind(input, p -> {
            input.setTextColor(p.text);
            input.setHintTextColor(p.muted);
            input.setHighlightColor(p.selected);
        });
        bar.addView(input, new LinearLayout.LayoutParams(0, dp(48), 1));
        theme.bind(bar, p -> bar.setBackground(PhoneTheme.shape(bar, p.surface,
                input.hasFocus() ? p.accent : p.border, input.hasFocus() ? 2 : 1)));
        input.setOnFocusChangeListener((v, focused) -> {
            theme.applyTo(bar);
            ViewCompat.requestApplyInsets(activity.findViewById(R.id.root));
        });
        clear = addAction(theme, tag + "Clear", R.drawable.player_close, R.string.browse_search_clear, () -> {
            input.setText("");
            focus();
        });
        clear.setVisibility(View.GONE);
        onChange(text -> clear.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE));
        theme.applyTo(bar);
    }

    void onChange(Consumer<String> change) {
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                change.accept(text.toString());
            }
            @Override public void afterTextChanged(Editable value) { }
        });
    }

    void show(boolean open) { bar.setVisibility(open ? View.VISIBLE : View.GONE); }

    void focus() {
        if (!input.requestFocus()) return;
        input.post(() -> {
            if (input.isShown() && input.hasFocus()) ime.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    void hideKeyboard() { ime.hideSoftInputFromWindow(input.getWindowToken(), 0); }

    ImageButton addAction(PhoneTheme theme, String tag, int drawable, int label, Runnable action) {
        var button = new ImageButton(bar.getContext());
        button.setTag(tag);
        button.setImageResource(drawable);
        describe(button, label);
        styleAction(button, theme);
        button.setOnClickListener(v -> action.run());
        bar.addView(button, new LinearLayout.LayoutParams(dp(48), dp(48)));
        return button;
    }

    static void describe(ImageButton button, int label) {
        CharSequence text = button.getResources().getText(label);
        button.setContentDescription(text);
        button.setTooltipText(text);
    }

    static void styleAction(ImageButton button, PhoneTheme theme) {
        int padding = PhoneTheme.dp(button, 12);
        button.setPadding(padding, padding, padding, padding);
        button.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        theme.bind(button, p -> {
            var colors = new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled}, new int[0]},
                    new int[]{p.border, p.accent});
            button.setImageTintList(colors);
            var background = new StateListDrawable();
            background.addState(new int[]{android.R.attr.state_focused}, PhoneTheme.shape(button, p.selected, p.accent, 2));
            background.addState(new int[]{android.R.attr.state_pressed}, PhoneTheme.shape(button, p.selected, p.selected, 0));
            int fill = button.isSelected() ? p.selected : 0;
            background.addState(new int[0], PhoneTheme.shape(button, fill, fill, 0));
            button.setBackground(background);
        });
        theme.applyTo(button);
    }

    private int dp(int value) { return PhoneTheme.dp(bar, value); }
}
