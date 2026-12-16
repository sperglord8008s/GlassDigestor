// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile.recovery;

import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Discovers movable fMP4 fragments independently of damaged top-level box boundaries. */
public final class FragmentCarve {
    public static final long MAX_BYTES = 64L * 1024 * 1024;
    private static final int MAX_ANCHORS = 4096, MAX_PAIRS = 256;
    private static final int MAX_MOOF_BYTES = 1024 * 1024, MAX_CHILDREN = 1024;
    private static final int MAX_SAMPLES = 65536;
    private static final int MOOF = 0x6d6f6f66;

    public enum Stop { RANGE_END, ANCHOR_LIMIT, PAIR_LIMIT, INTERRUPTED }

    public static final class Pair {
        public final long offset, moofBytes, mdatBytes, observedMdatBytes, declaredMdatBytes, samples;
        public final int mdatHeaderBytes;

        private Pair(IsoBmffScan.Box moof, IsoBmffScan.Box mdat, long samples, long lastSampleEnd) {
            offset = moof.offset;
            moofBytes = moof.availableSize;
            observedMdatBytes = mdat.availableSize;
            mdatBytes = mdat.complete() ? observedMdatBytes : lastSampleEnd - mdat.offset;
            declaredMdatBytes = mdat.declaredSize;
            mdatHeaderBytes = mdat.headerSize;
            this.samples = samples;
        }
    }

    public static final class Report {
        public final List<Pair> pairs;
        public final Stop stop;
        public final long stopOffset;
        public final int examinedAnchors;

        private Report(List<Pair> pairs, Stop stop, long stopOffset, int examinedAnchors) {
            this.pairs = Collections.unmodifiableList(pairs);
            this.stop = stop;
            this.stopOffset = stopOffset;
            this.examinedAnchors = examinedAnchors;
        }
    }

    private FragmentCarve() {}

    public static Report scan(FileChannel input, long offset, long length, BooleanSupplier cancelled)
            throws IOException {
        long size = input.size();
        if (offset < 0 || offset > size || length <= 0 || length > size - offset || length > MAX_BYTES)
            throw new IllegalArgumentException("Fragment carving range exceeds its limits");
        long end = offset + length, position = offset, nextAnchor = offset;
        int window = 0, anchors = 0;
        List<Pair> pairs = new ArrayList<>();
        ByteBuffer buffer = ByteBuffer.allocate(65536);
        while (position < end) {
            if (cancelled.getAsBoolean())
                return new Report(pairs, Stop.INTERRUPTED, Math.max(nextAnchor, position - 7), anchors);
            buffer.clear();
            buffer.limit((int) Math.min(buffer.capacity(), end - position));
            if (input.read(buffer, position) <= 0) throw new EOFException("Fragment source shortened");
            buffer.flip();
            while (buffer.hasRemaining()) {
                window = (window << 8) | (buffer.get() & 255);
                long start = position++ - 7;
                if (start < nextAnchor || window != MOOF) continue;
                if (anchors == MAX_ANCHORS) return new Report(pairs, Stop.ANCHOR_LIMIT, start, anchors);
                Pair pair;
                try {
                    pair = candidate(input, start, end, cancelled);
                } catch (InterruptedIOException stop) {
                    if (!cancelled.getAsBoolean()) throw stop;
                    return new Report(pairs, Stop.INTERRUPTED, start, anchors);
                }
                anchors++;
                if (pair == null) continue;
                pairs.add(pair);
                nextAnchor = pair.offset + pair.moofBytes + pair.mdatBytes;
                if (pairs.size() == MAX_PAIRS && nextAnchor < end)
                    return new Report(pairs, Stop.PAIR_LIMIT, nextAnchor, anchors);
            }
        }
        return new Report(pairs, Stop.RANGE_END, end, anchors);
    }

    private static Pair candidate(FileChannel input, long start, long end, BooleanSupplier cancelled)
            throws IOException {
        List<IsoBmffScan.Box> boxes = IsoBmffScan.scan(input, start, end, 2, cancelled).boxes;
        if (boxes.size() != 2) return null;
        IsoBmffScan.Box moof = boxes.get(0), mdat = boxes.get(1);
        if (!moof.type.equals("moof") || !mdat.type.equals("mdat") || !moof.complete()
                || moof.extendsToEof || mdat.extendsToEof || moof.availableSize > MAX_MOOF_BYTES)
            return null;
        IsoBmffScan.Report children = children(input, moof, cancelled);
        if (children.stop != IsoBmffScan.Stop.EOF) return null;
        List<SampleSpan> spans = new ArrayList<>();
        boolean header = false;
        for (IsoBmffScan.Box child : children.boxes) {
            if (child.type.equals("mfhd") && !header && child.availableSize - child.headerSize == 8) {
                ByteBuffer fullbox = payload(input, child);
                if (fullbox.getInt() != 0) return null;
                header = true;
            } else if (!child.type.equals("traf")
                    || !track(input, moof.offset, mdat, child, spans, cancelled)) {
                return null;
            }
        }
        if (!header || spans.isEmpty()) return null;
        spans.sort(Comparator.comparingLong(span -> span.start));
        long previousEnd = mdat.offset + mdat.headerSize, count = 0;
        for (SampleSpan span : spans) {
            if (span.start < previousEnd) return null;
            previousEnd = span.end;
            count += span.count;
            if (count > MAX_SAMPLES) return null;
        }
        return new Pair(moof, mdat, count, previousEnd);
    }

    private static boolean track(FileChannel input, long base, IsoBmffScan.Box media,
            IsoBmffScan.Box track, List<SampleSpan> spans, BooleanSupplier cancelled) throws IOException {
        IsoBmffScan.Report children = children(input, track, cancelled);
        if (children.stop != IsoBmffScan.Stop.EOF || children.boxes.size() < 2) return false;
        IsoBmffScan.Box header = children.boxes.get(0);
        if (!header.type.equals("tfhd") || header.availableSize - header.headerSize > 24) return false;
        ByteBuffer tfhd = payload(input, header);
        if (tfhd.remaining() < 8) return false;
        int flags = tfhd.getInt();
        if ((flags & ~0x02003a) != 0 || (flags & 0x020000) == 0 || tfhd.getInt() == 0
                || tfhd.remaining() != Integer.bitCount(flags & 0x3a) * 4) return false;
        if ((flags & 2) != 0) tfhd.getInt();
        if ((flags & 8) != 0) tfhd.getInt();
        long defaultSize = (flags & 16) != 0 ? Integer.toUnsignedLong(tfhd.getInt()) : 0;
        long next = -1;
        for (int i = 1; i < children.boxes.size(); i++) {
            if (cancelled.getAsBoolean()) throw new InterruptedIOException("Fragment validation stopped");
            IsoBmffScan.Box child = children.boxes.get(i);
            if (child.type.equals("tfdt") || child.type.equals("sdtp")) continue;
            if (!child.type.equals("trun") || spans.size() == MAX_CHILDREN) return false;
            SampleSpan span = samples(payload(input, child), base, next, defaultSize, media);
            if (span == null) return false;
            spans.add(span);
            next = span.end;
        }
        return next >= 0;
    }

    private static SampleSpan samples(ByteBuffer trun, long base, long next, long defaultSize,
            IsoBmffScan.Box media) {
        if (trun.remaining() < 8) return null;
        int flags = trun.getInt();
        int count = trun.getInt();
        if ((flags & ~0x01000f05) != 0 || (flags & 0x404) == 0x404 || count <= 0 || count > MAX_SAMPLES)
            return null;
        int sampleWidth = Integer.bitCount(flags & 0xf00) * 4;
        int extra = Integer.bitCount(flags & 5) * 4;
        if (trun.remaining() != extra + sampleWidth * count) return null;
        long begin = next;
        if ((flags & 1) != 0) {
            int relative = trun.getInt();
            if (relative < 0 || relative > Long.MAX_VALUE - base) return null;
            begin = base + relative;
        }
        long end = media.offset + media.availableSize;
        if (begin < media.offset + media.headerSize || begin >= end) return null;
        if ((flags & 4) != 0) trun.getInt();
        long bytes;
        if ((flags & 0x200) != 0) {
            bytes = 0;
            int sizeOffset = (flags & 0x100) != 0 ? 4 : 0;
            int firstSize = trun.position() + sizeOffset;
            for (int i = 0; i < count; i++) {
                long size = Integer.toUnsignedLong(trun.getInt(firstSize + i * sampleWidth));
                if (size == 0 || size > end - begin - bytes) return null;
                bytes += size;
            }
        } else {
            if (defaultSize == 0 || defaultSize > (end - begin) / count) return null;
            bytes = defaultSize * count;
        }
        return new SampleSpan(begin, begin + bytes, count);
    }

    private static final class SampleSpan {
        final long start, end;
        final int count;

        SampleSpan(long start, long end, int count) {
            this.start = start;
            this.end = end;
            this.count = count;
        }
    }

    private static ByteBuffer payload(FileChannel input, IsoBmffScan.Box box) throws IOException {
        ByteBuffer data = ByteBuffer.allocate((int) (box.availableSize - box.headerSize));
        while (data.hasRemaining()) {
            if (input.read(data, box.offset + box.headerSize + data.position()) <= 0)
                throw new EOFException("Fragment metadata shortened");
        }
        data.flip();
        return data;
    }

    private static IsoBmffScan.Report children(FileChannel input, IsoBmffScan.Box parent,
            BooleanSupplier cancelled) throws IOException {
        return IsoBmffScan.scan(input, parent.offset + parent.headerSize,
                parent.offset + parent.availableSize, MAX_CHILDREN, cancelled);
    }

    public static byte[] shortenedMdatHeader(long bytes, int headerBytes) {
        if (bytes <= headerBytes || (headerBytes != 8 && headerBytes != 16)
                || (headerBytes == 8 && bytes > 0xffffffffL))
            throw new IllegalArgumentException("Invalid repaired mdat size");
        ByteBuffer header = ByteBuffer.allocate(headerBytes);
        header.putInt(headerBytes == 16 ? 1 : (int) bytes).putInt(0x6d646174);
        if (headerBytes == 16) header.putLong(bytes);
        return header.array();
    }
}
