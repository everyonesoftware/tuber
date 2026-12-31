package com.everyonesoftware.yourtube;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.regex.Pattern;

/** Literal player-context discovery and tracking URL validation; never executes or follows provider code. */
final class WatchPlayerContext {
    private static final Pattern SCRIPT_PATH = Pattern.compile("\"(?:jsUrl|PLAYER_JS_URL)\"\\s*:\\s*\"(/s/player/[A-Za-z0-9_-]+/player_ias(?:_[A-Za-z0-9_-]+)?\\.vflset/[A-Za-z0-9_-]+/base\\.js)\"");
    // A malformed assignment is a match with no value, so it cannot hide beside a valid one.
    private static final Pattern TIMESTAMP = Pattern.compile("(?:\"signatureTimestamp\"|'signatureTimestamp'|(?<![\\w$])signatureTimestamp)\\s*:(?:\\s*([1-9][0-9]{0,8})(?=\\s*[,}]))?");

    private WatchPlayerContext() { }

    static String scriptPath(String html) {
        var matches = SCRIPT_PATH.matcher(html.replace("\\/", "/"));
        String path = null;
        while (matches.find()) {
            String found = matches.group(1);
            if (path != null && !path.equals(found)) return null;
            path = found;
        }
        return path;
    }

    static int signatureTimestamp(String script) {
        var matches = TIMESTAMP.matcher(script);
        String timestamp = null;
        while (matches.find()) {
            String found = matches.group(1);
            if (found == null || (timestamp != null && !timestamp.equals(found))) return 0;
            timestamp = found;
        }
        return timestamp == null ? 0 : Integer.parseInt(timestamp);
    }

    static String trackingQuery(String url) {
        if (url.length() > 8192) return null;
        try {
            URI uri = URI.create(url);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || (uri.getPort() != -1 && uri.getPort() != 443)
                    || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || !"/api/stats/watchtime".equals(uri.getRawPath()) || uri.getRawQuery() == null) return null;
            String host = uri.getHost();
            if (!"www.youtube.com".equalsIgnoreCase(host) && !"s.youtube.com".equalsIgnoreCase(host)
                    && !"youtube.com".equalsIgnoreCase(host)) return null;
            var values = new HashMap<String, String>();
            for (String pair : uri.getRawQuery().split("&")) {
                int separator = pair.indexOf('=');
                String name = decode(separator < 0 ? pair : pair.substring(0, separator));
                if (!"ei".equals(name) && !"vm".equals(name) && !"of".equals(name)) continue;
                if (separator < 0) return null;
                String value = decode(pair.substring(separator + 1).replace('+', ' '));
                if (value.codePoints().allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c))
                        || value.codePoints().anyMatch(Character::isISOControl) || values.putIfAbsent(name, value) != null) return null;
            }
            if (values.size() != 3) return null;
            return "&ei=" + encode(values.get("ei")) + "&vm=" + encode(values.get("vm")) + "&of=" + encode(values.get("of"));
        } catch (IllegalArgumentException | CharacterCodingException ignored) {
            return null;
        }
    }

    // URI has already validated percent syntax. Decode without silently replacing invalid UTF-8.
    private static String decode(String value) throws CharacterCodingException {
        int i = value.indexOf('%');
        if (i < 0) return value;
        var text = new StringBuilder(value.substring(0, i));
        var bytes = new ByteArrayOutputStream();
        while (i < value.length()) {
            if (value.charAt(i) != '%') {
                text.append(value.charAt(i++));
                continue;
            }
            bytes.reset();
            do {
                bytes.write(Character.digit(value.charAt(i + 1), 16) * 16 + Character.digit(value.charAt(i + 2), 16));
                i += 3;
            } while (i < value.length() && value.charAt(i) == '%');
            text.append(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())));
        }
        return text.toString();
    }

    private static String encode(String value) {
        String hex = "0123456789ABCDEF";
        var result = new StringBuilder();
        for (byte octet : value.getBytes(StandardCharsets.UTF_8)) {
            int c = octet & 0xff;
            if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9'
                    || c == '-' || c == '_' || c == '.' || c == '~') result.append((char) c);
            else result.append('%').append(hex.charAt(c >>> 4)).append(hex.charAt(c & 15));
        }
        return result.toString();
    }
}
