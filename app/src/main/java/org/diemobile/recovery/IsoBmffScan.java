// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile.recovery;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.io.EOFException;
import java.io.InterruptedIOException;
import java.util.function.BooleanSupplier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Read-only, bounded ISO BMFF top-level box inspection. No decoder or signature carving. */
public final class IsoBmffScan {
    public enum Stop { EOF, TRUNCATED_HEADER, INVALID_SIZE, TRUNCATED_BOX, BOX_LIMIT }
    public static final class Box {
        public final String type;
        public final long offset, declaredSize, availableSize;
        public final int headerSize;
        public final boolean extendsToEof;
        Box(String type,long offset,long declaredSize,long availableSize,int headerSize,boolean extendsToEof) {
            this.type=type; this.offset=offset; this.declaredSize=declaredSize;
            this.availableSize=availableSize; this.headerSize=headerSize; this.extendsToEof=extendsToEof;
        }
        public boolean complete() { return declaredSize == availableSize; }
    }
    public static final class Report {
        public final long fileSize, stopOffset;
        public final List<Box> boxes;
        public final Stop stop;
        Report(long size,long offset,List<Box> boxes,Stop stop) {
            fileSize=size; stopOffset=offset; this.boxes=Collections.unmodifiableList(new ArrayList<>(boxes)); this.stop=stop;
        }
        public boolean containsComplete(String type) {
            for (Box box:boxes) if(box.type.equals(type)&&box.complete()) return true;
            return false;
        }
        public boolean contains(String type) {
            for (Box box:boxes) if(box.type.equals(type)) return true;
            return false;
        }
        public boolean mediaWithoutObservedMovieBox() { return contains("mdat") && !containsComplete("moov"); }
    }
    public static Report scan(Path path,int maxBoxes) throws IOException {
        try (RandomAccessFile input = new RandomAccessFile(path.toFile(), "r")) {
            return scan(input.getChannel(), maxBoxes, () -> false);
        }
    }

    /** Uses positional reads and leaves descriptor ownership with the caller. */
    public static Report scan(FileChannel input, int maxBoxes, BooleanSupplier cancelled)
            throws IOException {
        return scan(input, 0, input.size(), maxBoxes, cancelled);
    }

    static Report scan(FileChannel input, long start, long end, int maxBoxes,
            BooleanSupplier cancelled) throws IOException {
        if (maxBoxes < 1) throw new IllegalArgumentException("maxBoxes must be positive");
        long pos = start;
        ByteBuffer headerBytes = ByteBuffer.allocate(8);
        List<Box> boxes=new ArrayList<>();
        while(pos<end) {
            if (cancelled.getAsBoolean()) throw new InterruptedIOException("Box scan stopped");
            if(boxes.size()>=maxBoxes) return new Report(end,pos,boxes,Stop.BOX_LIMIT);
            long remaining=end-pos;
            if(remaining<8) return new Report(end,pos,boxes,Stop.TRUNCATED_HEADER);
            readHeader(input, headerBytes, pos);
            long size = Integer.toUnsignedLong(headerBytes.getInt());
            String type = new String(headerBytes.array(), 4, 4, StandardCharsets.ISO_8859_1);
            int header=8; boolean toEof=size==0;
            if(size==1) {
                if(remaining<16) return new Report(end,pos,boxes,Stop.TRUNCATED_HEADER);
                readHeader(input, headerBytes, pos + 8);
                size=headerBytes.getLong(); header=16;
                // Unsigned values larger than signed long cannot address a Java file.
                if(size<0) return new Report(end,pos,boxes,Stop.INVALID_SIZE);
            } else if(toEof) size=remaining;
            if(type.equals("uuid")) header+=16;
            if(size<header) return new Report(end,pos,boxes,Stop.INVALID_SIZE);
            if(remaining<header) return new Report(end,pos,boxes,Stop.TRUNCATED_HEADER);
            boxes.add(new Box(type,pos,size,Math.min(size,remaining),header,toEof));
            if(size>remaining) return new Report(end,pos,boxes,Stop.TRUNCATED_BOX);
            pos+=size; // size <= remaining, so no overflow or zero-length loop.
        }
        return new Report(end,pos,boxes,Stop.EOF);
    }

    private static void readHeader(FileChannel input, ByteBuffer bytes, long offset)
            throws IOException {
        bytes.clear();
        while (bytes.hasRemaining()) {
            if (input.read(bytes, offset + bytes.position()) <= 0)
                throw new EOFException("Could not read box header at " + offset);
        }
        bytes.flip();
    }

    private IsoBmffScan() {}
}
