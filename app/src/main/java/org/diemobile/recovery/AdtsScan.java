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

/** Carves runs of adjacent single-block AAC/ADTS frames with consistent headers. */
public final class AdtsScan {
    public static final int DEFAULT_MIN_FRAMES = 3;
    public static final int MAX_MIN_FRAMES = 16;
    public static final int MAX_RUNS = 512;
    public static final long MAX_SCAN_BYTES = 256L * 1024 * 1024;
    private static final int[] RATES = {
        96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350
    };

    private AdtsScan() {}

    public static final class Run {
        public final long offset, length, frames;
        public final int sampleRate, profile, channelConfiguration, mpegId;
        public final boolean endsAtInterruption;

        Run(long offset, long length, long frames, int config, boolean endsAtInterruption) {
            this.offset = offset;
            this.length = length;
            this.frames = frames;
            sampleRate = RATES[(config >> 3) & 15];
            profile = (config >> 7) & 3;
            channelConfiguration = config & 7;
            mpegId = (config >> 9) & 1;
            this.endsAtInterruption = endsAtInterruption;
        }
    }

    public enum Stop { RANGE_END, RUN_LIMIT, INTERRUPTED }

    public static final class Report {
        public final long stopOffset, resumeOffset;
        public final Stop stop;
        public final List<Run> runs;

        Report(long stopOffset, Stop stop, List<Run> runs) {
            this(stopOffset, stopOffset, stop, runs);
        }

        Report(long stopOffset, long resumeOffset, Stop stop, List<Run> runs) {
            this.stopOffset = stopOffset;
            this.resumeOffset = resumeOffset;
            this.stop = stop;
            this.runs = Collections.unmodifiableList(runs);
        }
    }

    public static Report scan(FileChannel input, long offset, long length, int minFrames,
            BooleanSupplier cancelled) throws IOException {
        long size = input.size();
        if (offset < 0 || offset > size || length < 0 || length > size - offset
                || length > MAX_SCAN_BYTES || minFrames < 2 || minFrames > MAX_MIN_FRAMES)
            throw new IllegalArgumentException("ADTS scan range or minimum-frame count is outside its limits");
        long end = offset + length;
        Reader reader = new Reader(input, offset, end);
        List<Run> runs = new ArrayList<>();
        long pos = offset;
        while (end - pos >= 7 && runs.size() < MAX_RUNS) {
            if (cancelled.getAsBoolean()) return new Report(pos, Stop.INTERRUPTED, runs);
            int first = header(reader, pos, end);
            if (first == 0) {
                pos++;
                continue;
            }

            int config = first >> 13;
            long next = pos + (first & 8191);
            long frames = 1;
            while (end - next >= 7) {
                if (cancelled.getAsBoolean()) {
                    if (frames < minFrames) return new Report(pos, Stop.INTERRUPTED, runs);
                    runs.add(new Run(pos, next - pos, frames, config, true));
                    // Recheck the anchor to keep any short compatible tail in the same run.
                    return new Report(next, pos, Stop.INTERRUPTED, runs);
                }
                int following = header(reader, next, end);
                if (following == 0 || following >> 13 != config) break;
                frames++;
                next += following & 8191;
            }
            if (frames >= minFrames) {
                runs.add(new Run(pos, next - pos, frames, config, false));
                pos = next;
            } else {
                pos++;
            }
        }
        return runs.size() == MAX_RUNS && end - pos >= 7
                ? new Report(pos, Stop.RUN_LIMIT, runs) : new Report(end, Stop.RANGE_END, runs);
    }

    /** Encodes a validated header's configuration and 13-bit frame length. */
    private static int header(Reader reader, long pos, long end) throws IOException {
        if (reader.get(pos) != 255) return 0;
        int flags = reader.get(pos + 1);
        if ((flags & 0xf6) != 0xf0) return 0;
        int format = reader.get(pos + 2);
        int rate = (format >> 2) & 15;
        if (rate >= RATES.length) return 0;
        int channelHighAndLength = reader.get(pos + 3);
        int channels = ((format & 1) << 2) | (channelHighAndLength >> 6);
        int frameLength = ((channelHighAndLength & 3) << 11)
                | (reader.get(pos + 4) << 3) | (reader.get(pos + 5) >> 5);
        int headerLength = (flags & 1) == 0 ? 9 : 7;
        if (frameLength <= headerLength || frameLength > end - pos
                || (reader.get(pos + 6) & 3) != 0) return 0;
        int mpegId = (flags >> 3) & 1;
        int config = (mpegId << 9) | ((format >> 6) << 7) | (rate << 3) | channels;
        return (config << 13) | frameLength;
    }

    private static final class Reader {
        private static final int BLOCK_SIZE = 65536;
        // An unsuccessful lookahead spans at most 15 * 8191 bytes. Keep its blocks
        // cached while returning to the previous position to resume bytewise discovery.
        private final ByteBuffer[] buffers = new ByteBuffer[4];
        private final long[] blocks = {-1, -1, -1, -1};
        private final FileChannel input;
        private final long startOffset, end;

        Reader(FileChannel input, long startOffset, long end) {
            this.input = input;
            this.startOffset = startOffset;
            this.end = end;
        }

        int get(long position) throws IOException {
            long block = (position - startOffset) / BLOCK_SIZE;
            long start = startOffset + block * BLOCK_SIZE;
            int slot = (int) (block % buffers.length);
            if (blocks[slot] != block) {
                ByteBuffer buffer = buffers[slot];
                if (buffer == null) buffers[slot] = buffer = ByteBuffer.allocate(BLOCK_SIZE);
                buffer.clear();
                buffer.limit((int) Math.min(BLOCK_SIZE, end - start));
                while (buffer.hasRemaining()) {
                    if (input.read(buffer, start + buffer.position()) <= 0)
                        throw new EOFException("ADTS scan input shortened or stalled");
                }
                blocks[slot] = block;
            }
            return buffers[slot].get((int) (position - start)) & 255;
        }
    }
}
