package com.everyonesoftware.yourtube;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/** A fixed, recycled strip. Changing videos must not rebuild the focused channel control. */
final class SubscriptionStrip extends RecyclerView.Adapter<SubscriptionStrip.Choice> {
    private final RecyclerView strip;
    private final PhoneTheme theme;
    private final VideoThumbnails artwork;
    private final Consumer<YouTubeAuth.SubscriptionChannel> select;
    private List<YouTubeAuth.SubscriptionChannel> channels = Collections.emptyList();
    private YouTubeAuth.SubscriptionChannel current;

    SubscriptionStrip(RecyclerView strip, PhoneTheme theme, VideoThumbnails artwork,
                      Consumer<YouTubeAuth.SubscriptionChannel> select) {
        this.strip = strip;
        this.theme = theme;
        this.artwork = artwork;
        this.select = select;
        strip.setLayoutManager(new LinearLayoutManager(strip.getContext(), RecyclerView.HORIZONTAL, false));
        strip.setItemAnimator(null);
        strip.setAdapter(this);
    }

    void render(boolean visible, List<YouTubeAuth.SubscriptionChannel> snapshot, YouTubeAuth.SubscriptionChannel selection) {
        if (channels != snapshot) {
            channels = snapshot;
            current = selection;
            notifyDataSetChanged();
        } else if (current != selection) {
            current = selection;
            for (int i = 0; i < strip.getChildCount(); i++) {
                var child = strip.getChildAt(i);
                var holder = (Choice) strip.getChildViewHolder(child);
                updateSelection(holder);
            }
        }
        strip.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    @Override public int getItemCount() { return channels.size() + 1; }

    @Override public Choice onCreateViewHolder(ViewGroup parent, int type) { return new Choice(parent.getContext()); }

    @Override public void onBindViewHolder(Choice holder, int position) {
        var channel = position == 0 ? null : channels.get(position - 1);
        holder.channel = channel;
        Context context = holder.itemView.getContext();
        String name = channel == null ? context.getString(R.string.subscriptions_all) : channel.name();
        holder.itemView.setTag("subscriptionChannel:" + (position == 0 ? "all" : position - 1));
        holder.itemView.setContentDescription(channel == null ? context.getString(R.string.subscriptions_all_accessible) : name);
        holder.itemView.setEnabled(channel == null || channel.reload() != null);
        holder.name.setText(name);
        holder.initial.setText(name.isEmpty() ? "?" : name.substring(0, name.offsetByCodePoints(0, 1)));
        holder.initial.setVisibility(channel == null ? View.GONE : View.VISIBLE);
        holder.all.setVisibility(channel == null ? View.VISIBLE : View.GONE);
        artwork.bindAvatar(holder.photo, channel == null ? null : channel.avatarUrl());
        updateSelection(holder);
    }

    @Override public void onViewRecycled(Choice holder) { artwork.bindAvatar(holder.photo, null); }

    private void updateSelection(Choice holder) {
        holder.itemView.setSelected(holder.channel == current);
        theme.applyTo(holder.itemView);
    }

    final class Choice extends RecyclerView.ViewHolder {
        final TextView name;
        final TextView initial;
        final ImageView all;
        final ImageView photo;
        YouTubeAuth.SubscriptionChannel channel;

        Choice(Context context) {
            super(new LinearLayout(context) {
                @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(info);
                    info.setClassName(Button.class.getName());
                }
            });
            var chip = (LinearLayout) itemView;
            chip.setOrientation(LinearLayout.VERTICAL);
            chip.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            chip.setLayoutParams(new RecyclerView.LayoutParams(dp(68), ViewGroup.LayoutParams.WRAP_CONTENT));
            chip.setMinimumHeight(dp(68));
            chip.setPadding(dp(2), dp(5), dp(2), dp(4));
            chip.setFocusable(true);
            chip.setOnClickListener(v -> {
                if (getBindingAdapterPosition() != RecyclerView.NO_POSITION && v.isShown()) select.accept(channel);
            });
            var ring = new FrameLayout(context);
            ring.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            var circle = new FrameLayout(context);
            circle.setBackground(oval(Color.WHITE, Color.TRANSPARENT, 0));
            circle.setClipToOutline(true);
            ring.addView(circle, new FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER));
            chip.addView(ring, new LinearLayout.LayoutParams(dp(40), dp(40)));
            initial = new TextView(context);
            initial.setGravity(Gravity.CENTER);
            initial.setTextSize(13);
            initial.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            circle.addView(initial, new FrameLayout.LayoutParams(-1, -1));
            all = new ImageView(context);
            all.setImageResource(R.drawable.ic_subscriptions_all);
            circle.addView(all, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
            photo = new ImageView(context);
            photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
            circle.addView(photo, new FrameLayout.LayoutParams(-1, -1));
            name = new TextView(context);
            name.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            name.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setTextSize(11);
            chip.addView(name, new LinearLayout.LayoutParams(-1, -2));
            theme.bind(chip, p -> {
                ring.setBackground(oval(Color.TRANSPARENT, chip.isSelected() ? p.accent : Color.TRANSPARENT, dp(2)));
                circle.setBackground(oval(p.selected, Color.TRANSPARENT, 0));
                all.setImageTintList(ColorStateList.valueOf(p.accent));
                initial.setTextColor(p.accent);
                name.setTextColor(chip.isSelected() ? p.accent : p.muted);
                name.setTypeface(Typeface.DEFAULT, chip.isSelected() ? Typeface.BOLD : Typeface.NORMAL);
                var focus = new StateListDrawable();
                focus.addState(new int[]{android.R.attr.state_focused}, PhoneTheme.shape(chip, Color.TRANSPARENT, p.accent, 2));
                focus.addState(new int[0], PhoneTheme.shape(chip, Color.TRANSPARENT, Color.TRANSPARENT, 0));
                chip.setForeground(new RippleDrawable(ColorStateList.valueOf(p.selected), focus,
                        PhoneTheme.shape(chip, Color.WHITE, Color.WHITE, 0)));
            });
        }
    }

    private int dp(int value) { return PhoneTheme.dp(strip, value); }

    private static GradientDrawable oval(int fill, int border, int stroke) {
        var drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.OVAL);
        drawable.setColor(fill);
        drawable.setStroke(stroke, border);
        return drawable;
    }
}
