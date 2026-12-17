package com.everyonesoftware.tuber.tv;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.regex.Pattern;

final class TvDiagnosticRetention {
    static final int MAX_BYTES = 256 * 1024;
    static final long MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000;
    private static final Pattern ROW = Pattern.compile("[0-9T:.Z-]+ (INFO|WARN|ERROR) [A-Z_]+(?: [0-9.dev-]+)?\\n");

    // Log records are ASCII and start with a UTC instant. Ignore incomplete or foreign rows.
    static byte[] retain(byte[] source, long now, int reserve) {
        var lines = new ArrayDeque<String>();
        int bytes = 0;
        String input = new String(source, StandardCharsets.US_ASCII);
        int start = 0;
        for (int end; (end = input.indexOf('\n', start)) >= 0; start = end + 1) {
            if (end - start > 160) continue;
            String row = input.substring(start, end + 1);
            int field = row.indexOf(' ');
            if (field < 20 || !ROW.matcher(row).matches()) continue;
            long time;
            try { time = Instant.parse(row.substring(0, field)).toEpochMilli(); }
            catch (java.time.DateTimeException | ArithmeticException invalid) { continue; }
            if (time <= now - MAX_AGE_MS || time > now) continue;
            lines.addLast(row);
            bytes += row.length();
            while (bytes > MAX_BYTES - reserve) bytes -= lines.removeFirst().length();
        }
        return String.join("", lines).getBytes(StandardCharsets.US_ASCII);
    }
}
