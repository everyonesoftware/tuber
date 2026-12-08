package com.everyonesoftware.yourtube;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Conservative parser for a single, directly indexed SIDX box. */
final class DashSegmentIndex {
    static final int MAX_BYTES = 64 * 1024;

    record Timeline(long timescale, long earliest, List<Long> durations) {}

    static Timeline parse(byte[] bytes, long indexEnd, long trackSize) {
        if (bytes.length < 32 || bytes.length > MAX_BYTES || indexEnd < 0 || indexEnd >= trackSize) return null;
        var box = ByteBuffer.wrap(bytes);
        if (box.getInt() != bytes.length || box.getInt() != 0x73696478) return null; // sidx
        int version = box.getInt();
        if (version != 0 && (version != 0x01000000 || bytes.length < 40)) return null;
        box.getInt(); // reference_ID: differs between tracks and is not a timeline property.
        long timescale = Integer.toUnsignedLong(box.getInt());
        long earliest = version == 0 ? Integer.toUnsignedLong(box.getInt()) : box.getLong();
        long firstOffset = version == 0 ? Integer.toUnsignedLong(box.getInt()) : box.getLong();
        if (timescale == 0 || earliest < 0 || firstOffset < 0 || firstOffset > trackSize - indexEnd - 1) return null;
        if (box.getShort() != 0) return null;
        int count = Short.toUnsignedInt(box.getShort());
        if (count < 2 || count * 12 != box.remaining()) return null;
        long position = indexEnd + 1 + firstOffset;
        long time = earliest;
        var durations = new ArrayList<Long>(count);
        for (int i = 0; i < count; i++) {
            int size = box.getInt(); // Negative denotes a nested SIDX, which is not eligible.
            long duration = Integer.toUnsignedLong(box.getInt());
            int sap = box.getInt();
            // Require an explicit type-1 access point at the segment start, not an unknown or delayed SAP.
            if (size <= 0 || size > trackSize - position || duration == 0 || time > Long.MAX_VALUE - duration
                    || sap != 0x90000000) return null;
            position += size;
            time += duration;
            durations.add(duration);
        }
        return new Timeline(timescale, earliest, Collections.unmodifiableList(durations));
    }

    private DashSegmentIndex() {}
}
