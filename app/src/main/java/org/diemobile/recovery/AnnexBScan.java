// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile.recovery;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Finds byte-exact AVC Annex B candidates headed by SPS, PPS and an IDR slice. */
public final class AnnexBScan {
    public static final long MAX_SCAN_BYTES = 256L * 1024 * 1024;
    private static final int MAX_RUNS = 512;
    public enum Stop { RANGE_END, RUN_LIMIT, INTERRUPTED }

    private AnnexBScan() {}

    public static final class Run {
        public final long offset, length, idrUnits;
        public final boolean endsAtScanBoundary;

        private Run(long offset, long end, long idrUnits, boolean endsAtScanBoundary) {
            this.offset = offset;
            this.length = end - offset;
            this.idrUnits = idrUnits;
            this.endsAtScanBoundary = endsAtScanBoundary;
        }
    }

    public static final class Report {
        public final List<Run> runs;
        public final long stopOffset;
        public final Stop stop;

        private Report(List<Run> runs, long stopOffset, Stop stop) {
            this.runs = Collections.unmodifiableList(runs);
            this.stopOffset = stopOffset;
            this.stop = stop;
        }
    }

    public static Report scanAvc(FileChannel input, long offset, long length,
            BooleanSupplier cancelled) throws IOException {
        long size = input.size();
        if (offset < 0 || offset > size || length < 0 || length > size - offset
                || length > MAX_SCAN_BYTES)
            throw new IllegalArgumentException("AVC scan range is outside its limits");

        ByteBuffer buffer = ByteBuffer.allocate(65536);
        Scan scan = new Scan();
        int zeros = 0;
        long end = offset + length;
        long pos = offset;
        while (pos < end) {
            if (cancelled.getAsBoolean()) {
                // A buffered, unclosed NAL may end inside the next start code.
                scan.flushValidated();
                return new Report(scan.runs, Math.max(offset, scan.resumeOffset(pos)), Stop.INTERRUPTED);
            }
            buffer.clear();
            buffer.limit((int) Math.min(buffer.capacity(), end - pos));
            if (input.read(buffer, pos) <= 0) throw new EOFException("AVC scan input shortened or stalled");
            buffer.flip();
            while (buffer.hasRemaining()) {
                int value = buffer.get() & 255;
                if (value == 1 && zeros >= 2) {
                    long next = pos - zeros;
                    scan.begin(next, pos + 1);
                    if (scan.runs.size() == MAX_RUNS)
                        return new Report(scan.runs, scan.resumeOffset(next), Stop.RUN_LIMIT);
                } else {
                    scan.observe(pos, value);
                }
                zeros = value == 0 ? Math.min(3, zeros + 1) : 0;
                pos++;
            }
        }
        scan.finish(end);
        return new Report(scan.runs, end, Stop.RANGE_END);
    }

    private static final class Scan {
        final List<Run> runs = new ArrayList<>();
        private long nal = -1, payload, anchor = -1, lastValidatedEnd, idrUnits;
        private int header, firstPayload;
        private boolean pps;

        void begin(long start, long content) {
            closeNal(start);
            nal = start;
            payload = content;
            header = firstPayload = -1;
        }

        void observe(long pos, int value) {
            if (nal < 0) return;
            if (pos == payload) header = value;
            if (pos == payload + 1) firstPayload = value;
        }

        private void closeNal(long end) {
            if (nal < 0) return;
            int type = header & 31;
            int ref = header & 0x60;
            long size = end - payload;
            if (size < 2 || header < 0 || (header & 128) != 0 || type < 1 || type > 12
                    || ((type == 5 || type == 7 || type == 8) && ref == 0)) {
                flush(nal, false);
                return;
            }
            if (type == 7) {
                flush(nal, false);
                // Header plus profile, constraints, level, and at least one RBSP byte.
                if (size >= 5 && firstPayload > 0) anchor = nal;
            } else if (anchor >= 0) {
                if (type == 8) pps = true;
                if (type >= 1 && type <= 5 && idrUnits == 0) {
                    // Require first_mb_in_slice == 0 on the first IDR slice.
                    if (type != 5 || !pps || (firstPayload & 128) == 0) {
                        flush(nal, false);
                        return;
                    }
                }
                if (type == 5) idrUnits++;
            }
            if (anchor >= 0) lastValidatedEnd = end;
        }

        long resumeOffset(long scannedOffset) {
            if (anchor >= 0) return anchor;
            return nal >= 0 ? nal : Math.max(0, scannedOffset - 3);
        }

        void flushValidated() {
            if (idrUnits > 0) {
                // Resume from the original anchor if a subsequent pass can see more of the span.
                runs.add(new Run(anchor, lastValidatedEnd, idrUnits, true));
            }
        }

        void finish(long end) {
            closeNal(end);
            if (runs.size() < MAX_RUNS) flush(end, true);
        }

        private void flush(long end, boolean boundary) {
            if (idrUnits > 0) runs.add(new Run(anchor, end, idrUnits, boundary));
            anchor = -1;
            idrUnits = 0;
            pps = false;
        }
    }
}
