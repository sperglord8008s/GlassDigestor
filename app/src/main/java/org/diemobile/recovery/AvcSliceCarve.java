// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile.recovery;

import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Searches for length-prefixed AVC slices amongst other tracks or unknown bytes. */
public final class AvcSliceCarve {
    public static final int MAX_SPANS = 4096;
    public static final int MAX_PROBES = 96000;
    public static final long MAX_PROBE_BYTES = 2 * AvcSampleRecovery.MAX_BYTES;
    private static final int BLOCK = 65536;

    public enum Stop { RANGE_END, SPAN_LIMIT, UNIT_LIMIT, PROBE_LIMIT, OUTPUT_LIMIT, INTERRUPTED }

    // Four-byte lengths become four-byte start codes. Each span keeps the same size.
    public static final class Span {
        public final long offset, length, outputOffset;
        public final int units;

        private Span(long offset, long length, long outputOffset, int units) {
            this.offset = offset;
            this.length = length;
            this.outputOffset = outputOffset;
            this.units = units;
        }
    }

    public static final class Report {
        public final List<Span> spans;
        public final Stop stop;
        public final long stopOffset, outputBytes, probeBytes;
        public final int units, idrUnits, referenceBytes, probes;

        private Report(AvcSliceCarve scan, Stop stop) {
            spans = Collections.unmodifiableList(scan.spans);
            this.stop = stop;
            stopOffset = scan.position;
            outputBytes = scan.written;
            referenceBytes = scan.prefix;
            units = scan.units;
            idrUnits = scan.idrs;
            probes = scan.probes;
            probeBytes = scan.probeBytes;
        }
    }

    private final List<Span> spans = new ArrayList<>();
    private long position, written, probeBytes;
    private int prefix, units, idrs, probes;

    private AvcSliceCarve() {}

    public static Report carve(FileChannel source, long offset, long length, AvcReference reference,
            OutputStream output, BooleanSupplier cancelled) throws IOException {
        AvcSampleRecovery.checkRange(source, offset, length);
        if (reference.lengthBytes != 4)
            throw new IOException("Interleaved AVC search requires four-byte NAL lengths");
        AvcSliceCarve scan = new AvcSliceCarve();
        scan.position = offset;
        return new Report(scan, scan.search(source, offset + length, reference, output, cancelled));
    }

    private Stop search(FileChannel source, long end, AvcReference reference, OutputStream output,
            BooleanSupplier cancelled) throws IOException {
        ByteBuffer window = ByteBuffer.allocate((int)Math.min(BLOCK + 5, end - position));
        ByteBuffer unit = ByteBuffer.allocate((int)Math.min(AvcSampleRecovery.MAX_NAL_BYTES, end - position));
        long nextBlock = position, base = position;
        while (end - position >= 6) {
            if (cancelled.getAsBoolean()) return Stop.INTERRUPTED;
            if (position >= nextBlock) {
                base = position;
                fill(source, window, base, (int)Math.min(end - base, window.capacity()));
                nextBlock = base + Math.min(end - base, BLOCK);
            }
            // Keep five lookahead bytes at a block seam. No per-byte channel reads.
            int limit = (int)Math.min(nextBlock - base, end - base - 5);
            int at = (int)(position - base);
            for (; at < limit; at++) {
                if (window.get(at) != 0) continue;
                int header = window.get(at + 4) & 255, type = header & 31;
                if ((header & 128) != 0 || (type != 5 && (idrs == 0 || type != 1))) continue;
                int size = window.getInt(at);
                if (size >= 2 && size <= unit.capacity() && size <= end - base - at - 4) break;
            }
            position = base + at;
            if (at == limit) continue;
            Span last = spans.isEmpty() ? null : spans.get(spans.size() - 1);
            boolean gap = last == null || position != last.offset + last.length;
            int bytes = window.getInt(at);
            if (probes == MAX_PROBES) return Stop.PROBE_LIMIT;
            probes++;
            byte[] probe = AvcReference.read(source, position + 4, Math.min(bytes, 96), bytes).array();
            if (AvcSampleRecovery.checkSlice(probe, reference, idrs == 0, gap) != null) {
                position++;
                continue;
            }
            // Bound overlapping candidate reads even for deliberately nested lengths.
            if (bytes > MAX_PROBE_BYTES - probeBytes) return Stop.PROBE_LIMIT;
            probeBytes += bytes;
            fill(source, unit, position + 4, bytes);
            if (!escaped(unit.array(), bytes)) {
                position++;
                continue;
            }
            if (gap && spans.size() == MAX_SPANS) return Stop.SPAN_LIMIT;
            if (units == AvcSampleRecovery.MAX_UNITS) return Stop.UNIT_LIMIT;
            if (units == 0) {
                prefix = AvcSampleRecovery.writePrefix(reference, output);
                written = prefix;
            }
            if (bytes + 4 > AvcSampleRecovery.MAX_BYTES - written) return Stop.OUTPUT_LIMIT;
            output.write(AvcReference.START_CODE);
            output.write(unit.array(), 0, bytes);
            if (gap) spans.add(new Span(position, bytes + 4, written, 1));
            else spans.set(spans.size() - 1, new Span(last.offset, last.length + bytes + 4,
                    last.outputOffset, last.units + 1));
            if ((probe[0] & 31) == 5) idrs++;
            units++;
            position += bytes + 4;
            written += bytes + 4;
        }
        position = end;
        return Stop.RANGE_END;
    }

    /** Reject unescaped start codes and illegal emulation-prevention sequences inside a slice. */
    private static boolean escaped(byte[] unit, int length) {
        int zeros = 0;
        for (int i = 1; i < length; i++) {
            int b = unit[i] & 255;
            if (zeros == 2) {
                if (b < 3 || (b == 3 && (i + 1 == length || (unit[i + 1] & 255) > 3))) return false;
                zeros = 0;
            }
            if (b == 0) zeros++;
            else zeros = 0;
        }
        return true;
    }

    private static void fill(FileChannel source, ByteBuffer buffer, long offset, int bytes) throws IOException {
        buffer.clear();
        buffer.limit(bytes);
        while (buffer.hasRemaining()) {
            if (source.read(buffer, offset + buffer.position()) <= 0) throw new EOFException("AVC source shortened");
        }
    }
}
