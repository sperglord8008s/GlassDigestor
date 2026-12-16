// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile.recovery;

import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

/** Rewraps a contiguous run of length-prefixed AVC units as an Annex B derivative. */
public final class AvcSampleRecovery {
    public static final long MAX_BYTES = 64L * 1024 * 1024;
    public static final int MAX_NAL_BYTES = 4 * 1024 * 1024, MAX_UNITS = 24000;

    public enum Stop {
        RANGE_END, TRUNCATED_UNIT, INVALID_UNIT, NEEDS_IDR, CONFIGURATION_MISMATCH, LIMIT, INTERRUPTED
    }

    public static final class Report {
        public final long stopOffset, outputBytes;
        public final int units, idrUnits, referenceBytes;
        public final Stop stop;

        private Report(long position, long written, int units, int idrs, int prefix, Stop stop) {
            stopOffset = position;
            outputBytes = written;
            this.units = units;
            idrUnits = idrs;
            referenceBytes = prefix;
            this.stop = stop;
        }
    }

    private AvcSampleRecovery() {}

    public static Report recover(FileChannel source, long offset, long length, AvcReference reference,
            OutputStream output, BooleanSupplier cancelled) throws IOException {
        checkRange(source, offset, length);
        int prefix = writePrefix(reference, output);
        long position = offset, end = offset + length, written = prefix;
        int units = 0, idrs = 0;
        Stop stop = Stop.RANGE_END;
        ByteBuffer copy = ByteBuffer.allocate(65536);
        while (position < end) {
            if (cancelled.getAsBoolean()) { stop = Stop.INTERRUPTED; break; }
            if (end - position < reference.lengthBytes) { stop = Stop.TRUNCATED_UNIT; break; }
            ByteBuffer field = AvcReference.read(source, position, reference.lengthBytes, end - position);
            long bytes = 0;
            while (field.hasRemaining()) bytes = (bytes << 8) | (field.get() & 255);
            long nal = position + reference.lengthBytes;
            if (bytes < 2) { stop = Stop.INVALID_UNIT; break; }
            if (bytes > end - nal) { stop = Stop.TRUNCATED_UNIT; break; }
            if (units == MAX_UNITS || bytes > MAX_NAL_BYTES || bytes + 4 > MAX_BYTES - written) {
                stop = Stop.LIMIT;
                break;
            }
            byte[] probe = AvcReference.read(source, nal, (int) Math.min(bytes, 96), bytes).array();
            int header = probe[0] & 255, type = header & 31;
            if ((header & 128) != 0) { stop = Stop.INVALID_UNIT; break; }
            if (type == 1 || type == 5) {
                Stop issue = checkSlice(probe, reference, idrs == 0, false);
                if (issue != null) { stop = issue; break; }
                if (type == 5) idrs++;
            } else if (type == 7 || type == 8) {
                if (!matchesParameter(source, nal, bytes, type == 7 ? reference.sps : reference.pps)) {
                    stop = Stop.CONFIGURATION_MISMATCH;
                    break;
                }
            } else if (type != 6 && (type < 9 || type > 12)) {
                stop = Stop.INVALID_UNIT;
                break;
            }
            output.write(AvcReference.START_CODE);
            copyUnit(source, nal, bytes, copy, output);
            written += 4 + bytes;
            position = nal + bytes;
            units++;
        }
        return new Report(position, written, units, idrs, prefix, stop);
    }

    static void checkRange(FileChannel source, long offset, long length) throws IOException {
        long size = source.size();
        if (offset < 0 || offset > size || length <= 0 || length > size - offset || length > MAX_BYTES)
            throw new IllegalArgumentException("AVC payload range exceeds its limits");
    }

    static int writePrefix(AvcReference reference, OutputStream output) throws IOException {
        int prefix = 0;
        for (byte[][] sets : new byte[][][]{reference.sps, reference.pps}) {
            for (byte[] parameter : sets) {
                if (parameter == null) continue;
                output.write(AvcReference.START_CODE);
                output.write(parameter);
                prefix += 4 + parameter.length;
            }
        }
        return prefix;
    }

    /** Caller has already checked forbidden_zero_bit and the type (1 or 5). */
    static Stop checkSlice(byte[] probe, AvcReference reference, boolean needsIdr, boolean afterGap) {
        int header = probe[0] & 255, type = header & 31;
        try {
            AvcReference.Bits bits = new AvcReference.Bits(probe, 1);
            int first = bits.ue(), slice = bits.ue(), pps = bits.ue();
            if (slice > 9 || (type == 5 && ((header & 96) == 0 || slice % 5 != 2))
                    || (afterGap && first != 0)) return Stop.INVALID_UNIT;
            if (pps >= reference.pps.length || reference.pps[pps] == null)
                return Stop.CONFIGURATION_MISMATCH;
            if (needsIdr && (type != 5 || first != 0)) return Stop.NEEDS_IDR;
            return null;
        } catch (IOException malformed) {
            return Stop.INVALID_UNIT;
        }
    }

    private static boolean matchesParameter(FileChannel input, long offset, long size, byte[][] sets)
            throws IOException {
        if (size > 65535) return false;
        byte[] bytes = AvcReference.read(input, offset, (int) size, size).array();
        for (byte[] set : sets) if (Arrays.equals(set, bytes)) return true;
        return false;
    }

    private static void copyUnit(FileChannel source, long position, long bytes, ByteBuffer buffer, OutputStream out)
            throws IOException {
        while (bytes > 0) {
            buffer.clear();
            buffer.limit((int) Math.min(buffer.capacity(), bytes));
            int count = source.read(buffer, position);
            if (count <= 0) throw new EOFException("AVC payload shortened");
            out.write(buffer.array(), 0, count);
            position += count;
            bytes -= count;
        }
    }
}
