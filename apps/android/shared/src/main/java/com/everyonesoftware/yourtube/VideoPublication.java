package com.everyonesoftware.yourtube;

import com.everyonesoftware.tuber.shared.R;

import android.content.Context;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

final class VideoPublication {
    private VideoPublication() {}

    static String age(Context context, YouTubeAuth.Video video, LocalDate fallback) {
        if (video.publishedAge() != null && !video.publishedAge().trim().isEmpty()) return video.publishedAge();
        LocalDate today = LocalDate.now();
        String supplied = format(context, video.publishedDate(), today);
        return supplied != null ? supplied : format(context, fallback, today);
    }

    static String format(Context context, LocalDate published, LocalDate today) {
        if (published == null) return null;
        long days = ChronoUnit.DAYS.between(published, today);
        if (days < 0) return null;
        if (days == 0) return context.getString(R.string.video_published_today);
        long months = (today.getYear() - published.getYear()) * 12L + today.getMonthValue() - published.getMonthValue();
        if (published.plusMonths(months).isAfter(today)) months--;
        int resource = months >= 12 ? R.plurals.video_years_ago : months >= 1 ? R.plurals.video_months_ago
                : days >= 7 ? R.plurals.video_weeks_ago : R.plurals.video_days_ago;
        int count = (int) (months >= 12 ? months / 12 : months >= 1 ? months : days >= 7 ? days / 7 : days);
        return context.getResources().getQuantityString(resource, count, count);
    }

    static String byline(Context context, YouTubeAuth.Video video, String age) {
        String channel = video.channel();
        if (channel == null || channel.trim().isEmpty()) return age;
        return age == null ? channel : context.getString(R.string.video_byline, channel, age);
    }

    static String tooltip(Context context, YouTubeAuth.Video video, String age, LocalDate fallback) {
        if (age == null) return null;
        LocalDate date = video.publishedDate();
        if (date == null || date.isAfter(LocalDate.now())) date = fallback;
        if (date == null) return null;
        var locale = context.getResources().getConfiguration().getLocales().get(0);
        return context.getString(R.string.video_published_exact, date.format(java.time.format.DateTimeFormatter
                .ofLocalizedDate(java.time.format.FormatStyle.LONG).withLocale(locale)));
    }
}
