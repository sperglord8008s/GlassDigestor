// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile.recovery;

import java.io.IOException;
import java.io.EOFException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Recognizes a conservative subset of split fragmented MP4 suitable for a byte-copy trial. */
public final class FragmentLayout {
    private static final int CHILD_LIMIT = 4096;
    private static final int DEFAULT_BASE_IS_MOOF = 0x020000;
    private static final int BASE_DATA_OFFSET_PRESENT = 0x000001;

    private FragmentLayout() {}

    /** The contiguous stored ftyp/moov prefix of a fragmented reference, or zero. */
    public static long initializationLength(FileChannel input, IsoBmffScan.Report top,
            BooleanSupplier cancelled) throws IOException {
        if (top.boxes.size() < 2 || !top.boxes.get(0).type.equals("ftyp")) return 0;
        IsoBmffScan.Box fileType = top.boxes.get(0);
        IsoBmffScan.Box movie = top.boxes.get(1);
        if (!fileType.complete() || !movie.type.equals("moov") || !movie.complete()
                || movie.extendsToEof) return 0;
        IsoBmffScan.Report children = children(input, movie, cancelled);
        return children.stop == IsoBmffScan.Stop.EOF && children.contains("mvex")
                ? movie.offset + movie.availableSize : 0;
    }

    /**
     * Whole file is a sequence of complete moof/mdat pairs with explicit moof-relative bases.
     * This checks relocation prerequisites only. Track compatibility and sample extents are unknown.
     */
    public static boolean isRelocatableSequence(FileChannel input, IsoBmffScan.Report top,
            BooleanSupplier cancelled) throws IOException {
        List<IsoBmffScan.Box> boxes = top.boxes;
        if (top.stop != IsoBmffScan.Stop.EOF || boxes.isEmpty() || boxes.size() % 2 != 0)
            return false;
        for (int i = 0; i < boxes.size(); i += 2) {
            IsoBmffScan.Box fragment = boxes.get(i), media = boxes.get(i + 1);
            if (!fragment.type.equals("moof") || !media.type.equals("mdat")
                    || !checkFragment(input, fragment, cancelled)) return false;
        }
        return true;
    }

    /** Writes a derivative to a caller-owned sink using lengths from isolated analysis. */
    public static void writeTrial(FileChannel reference, long referenceLength,
            long initializationLength, FileChannel source, long sourceLength, OutputStream output,
            BooleanSupplier cancelled) throws IOException {
        if (initializationLength <= 0 || initializationLength > referenceLength || sourceLength <= 0
                || reference.size() != referenceLength || source.size() != sourceLength)
            throw new IOException("Fragment input lengths differ from the analyzed ranges");
        ByteBuffer buffer = ByteBuffer.allocate(65536);
        copyPrefix(reference, initializationLength, output, buffer, cancelled);
        copyPrefix(source, sourceLength, output, buffer, cancelled);
    }

    private static void copyPrefix(FileChannel input, long length, OutputStream output,
            ByteBuffer buffer, BooleanSupplier cancelled) throws IOException {
        long position = 0;
        while (position < length) {
            if (cancelled.getAsBoolean()) throw new InterruptedIOException("Fragment trial stopped");
            buffer.clear();
            buffer.limit((int) Math.min(buffer.capacity(), length - position));
            int count = input.read(buffer, position);
            if (count <= 0) throw new EOFException("Fragment input ended at " + position);
            output.write(buffer.array(), 0, count);
            position += count;
        }
    }

    private static boolean checkFragment(FileChannel input, IsoBmffScan.Box fragment,
            BooleanSupplier cancelled) throws IOException {
        IsoBmffScan.Report children = children(input, fragment, cancelled);
        if (children.stop != IsoBmffScan.Stop.EOF || !children.contains("mfhd")) return false;
        boolean track = false;
        for (IsoBmffScan.Box child : children.boxes) {
            if (child.type.equals("mfhd")) continue;
            if (!child.type.equals("traf") || !checkTrack(input, child, cancelled)) return false;
            track = true;
        }
        return track;
    }

    private static boolean checkTrack(FileChannel input, IsoBmffScan.Box track,
            BooleanSupplier cancelled) throws IOException {
        IsoBmffScan.Report children = children(input, track, cancelled);
        if (children.stop != IsoBmffScan.Stop.EOF || !children.contains("trun")) return false;
        boolean foundHeader = false;
        for (IsoBmffScan.Box child : children.boxes) {
            switch (child.type) {
                case "tfhd":
                    if (foundHeader || child.availableSize - child.headerSize < 8) return false;
                    ByteBuffer flags = ByteBuffer.allocate(4);
                    long offset = child.offset + child.headerSize;
                    while (flags.hasRemaining()) {
                        if (input.read(flags, offset + flags.position()) <= 0) return false;
                    }
                    int value = flags.getInt(0);
                    if ((value >>> 24) != 0 || (value & DEFAULT_BASE_IS_MOOF) == 0
                            || (value & BASE_DATA_OFFSET_PRESENT) != 0) return false;
                    foundHeader = true;
                    break;
                case "tfdt":
                case "trun":
                case "sdtp":
                    break;
                default:
                    return false;
            }
        }
        return foundHeader;
    }

    private static IsoBmffScan.Report children(FileChannel input, IsoBmffScan.Box parent,
            BooleanSupplier cancelled) throws IOException {
        return IsoBmffScan.scan(input, parent.offset + parent.headerSize,
                parent.offset + parent.availableSize, CHILD_LIMIT, cancelled);
    }
}
