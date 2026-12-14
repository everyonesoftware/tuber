package com.everyonesoftware.yourtube;

import android.content.Context;
import android.os.Build;
import android.text.InputFilter;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import com.everyonesoftware.tuber.tv.R;
import java.util.function.BiConsumer;

/** A new draft per opening; selecting a visibility or editing the name has no network effect. */
final class TvPlaylistEditor extends LinearLayout {
    private static final int MAX_TITLE = 500; // Match the shared playlist client.
    final EditText name;

    TvPlaylistEditor(Context context, BiConsumer<String, VideoAccountClient.Visibility> submit, Runnable cancel) {
        super(context);
        setOrientation(VERTICAL);
        name = new EditText(context) {
            @Override public boolean onKeyDown(int code, KeyEvent event) {
                return moveToPrivacy(code) || super.onKeyDown(code, event);
            }

            @Override public boolean onKeyPreIme(int code, KeyEvent event) {
                // The editor may retain an input connection after the keyboard was hidden.
                if (Build.VERSION.SDK_INT >= 30 && event.getAction() == KeyEvent.ACTION_DOWN) {
                    var insets = getRootWindowInsets();
                    if (insets != null && !insets.isVisible(WindowInsets.Type.ime()) && moveToPrivacy(code)) return true;
                }
                return super.onKeyPreIme(code, event);
            }

            private boolean moveToPrivacy(int code) {
                if (code != KeyEvent.KEYCODE_DPAD_DOWN) return false;
                var target = getRootView().findViewById(getNextFocusDownId());
                return target != null && target.requestFocus();
            }
        };
        name.setId(View.generateViewId());
        name.setHint(R.string.tv_playlist_name);
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        name.setSingleLine(true);
        name.setSaveEnabled(false);
        name.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        name.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MAX_TITLE)});
        addView(name, new LayoutParams(-1, -2));
        var visibility = new RadioGroup(context);
        visibility.setOrientation(HORIZONTAL);
        var privateChoice = choice(visibility, R.string.tv_playlist_private);
        var unlistedChoice = choice(visibility, R.string.tv_playlist_unlisted);
        var publicChoice = choice(visibility, R.string.tv_playlist_public);
        visibility.check(privateChoice.getId());
        addView(visibility, new LayoutParams(-1, -2));
        var actions = new LinearLayout(context);
        var create = button(actions, R.string.tv_playlist_create);
        var discard = button(actions, R.string.tv_playlist_cancel);
        addView(actions, new LayoutParams(-1, -2));
        name.setNextFocusDownId(privateChoice.getId());
        for (var option : new RadioButton[]{privateChoice, unlistedChoice, publicChoice}) {
            option.setNextFocusUpId(name.getId());
            option.setNextFocusDownId(create.getId());
        }
        create.setNextFocusUpId(privateChoice.getId());
        discard.setNextFocusUpId(privateChoice.getId());
        create.setOnClickListener(v -> {
            String title = name.getText().toString().trim();
            if (!validTitle(title)) {
                name.setError(context.getText(R.string.tv_playlist_invalid_name));
                name.requestFocus();
                return;
            }
            int checked = visibility.getCheckedRadioButtonId();
            var policy = checked == publicChoice.getId() ? VideoAccountClient.Visibility.PUBLIC
                    : checked == unlistedChoice.getId() ? VideoAccountClient.Visibility.UNLISTED
                    : VideoAccountClient.Visibility.PRIVATE;
            if (create.hasWindowFocus()) submit.accept(title, policy);
        });
        discard.setOnClickListener(v -> cancel.run());
    }

    private static boolean validTitle(String title) {
        if (title.length() > MAX_TITLE) return false;
        boolean nonblank = false;
        for (int i = 0; i < title.length();) {
            int cp = title.codePointAt(i);
            if (Character.isISOControl(cp) || cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE) return false;
            if (!Character.isWhitespace(cp) && !Character.isSpaceChar(cp)) nonblank = true;
            i += Character.charCount(cp);
        }
        return nonblank;
    }

    private static RadioButton choice(RadioGroup parent, int label) {
        var option = new RadioButton(parent.getContext());
        option.setId(View.generateViewId());
        option.setFocusable(true);
        option.setText(label);
        parent.addView(option);
        return option;
    }

    private static Button button(LinearLayout parent, int label) {
        var button = new Button(parent.getContext());
        button.setId(View.generateViewId());
        button.setText(label);
        button.setAllCaps(false);
        parent.addView(button);
        return button;
    }
}
