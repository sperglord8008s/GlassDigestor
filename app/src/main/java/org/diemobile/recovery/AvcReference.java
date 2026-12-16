// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile.recovery;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

/** Reads a unique AVC decoder configuration from checked ISO BMFF sample entries. */
public final class AvcReference {
    private static final int MAX_BOXES = 2048;
    private static final int MAX_CONFIG_BYTES = 65536;
    static final byte[] START_CODE = {0, 0, 0, 1};

    public final long offset;
    public final int lengthBytes;
    final byte[] record;
    final byte[][] sps = new byte[32][], pps = new byte[256][];

    private AvcReference(long offset, byte[] record) throws IOException {
        this.offset = offset;
        this.record = record;
        ByteBuffer data = ByteBuffer.wrap(record);
        if (data.remaining() < 7 || data.get() != 1) throw malformed();
        int profile = data.get() & 255;
        data.getShort(); // profile compatibility and level
        int lengths = data.get() & 255;
        int sequenceCount = data.get() & 255;
        if ((lengths & 0xfc) != 0xfc || (lengths & 3) == 2 || (sequenceCount & 0xe0) != 0xe0
                || (sequenceCount & 31) == 0) throw malformed();
        lengthBytes = (lengths & 3) + 1;
        for (int i = 0; i < (sequenceCount & 31); i++) {
            byte[] unit = unit(data, 7);
            if (unit.length < 5) throw malformed();
            save(sps, new Bits(unit, 4).ue(), unit);
        }
        if (!data.hasRemaining()) throw malformed();
        int pictures = data.get() & 255;
        if (pictures == 0) throw malformed();
        for (int i = 0; i < pictures; i++) {
            byte[] unit = unit(data, 8);
            Bits bits = new Bits(unit, 1);
            int id = bits.ue(), sequence = bits.ue();
            if (sequence >= sps.length || sps[sequence] == null) throw malformed();
            save(pps, id, unit);
        }
        if (data.hasRemaining()) {
            if ((profile != 100 && profile != 110 && profile != 122 && profile != 144)
                    || data.remaining() != 4 || (data.get() & 0xfc) != 0xfc
                    || (data.get() & 0xf8) != 0xf8 || (data.get() & 0xf8) != 0xf8 || data.get() != 0)
                throw new IOException("Unsupported AVC configuration extension");
        }
    }

    public static AvcReference read(FileChannel input, BooleanSupplier cancelled) throws IOException {
        IsoBmffScan.Box movie = unique(scan(input, 0, input.size(), cancelled), "moov");
        if (movie == null) throw new IOException("Reference has no readable movie box");
        AvcReference found = null;
        for (IsoBmffScan.Box track : children(input, movie, 0, cancelled).boxes) {
            if (!track.type.equals("trak")) continue;
            IsoBmffScan.Box node = track;
            for (String level : new String[]{"mdia", "minf", "stbl", "stsd"}) {
                node = unique(children(input, node, 0, cancelled), level);
                if (node == null) break;
            }
            if (node == null) continue;
            ByteBuffer header = read(input, node.offset + node.headerSize, 8, node.availableSize - node.headerSize);
            IsoBmffScan.Report entries = children(input, node, 8, cancelled);
            if (header.getInt() != 0 || header.getInt() != entries.boxes.size())
                throw new IOException("Invalid reference sample description table");
            for (IsoBmffScan.Box entry : entries.boxes) {
                if (!entry.type.equals("avc1") && !entry.type.equals("avc3")) continue;
                IsoBmffScan.Box config = unique(children(input, entry, 78, cancelled), "avcC");
                if (config == null || config.availableSize - config.headerSize > MAX_CONFIG_BYTES)
                    throw new IOException("Reference AVC configuration is unavailable or exceeds its limit");
                long offset = config.offset + config.headerSize;
                byte[] record = read(input, offset, (int) (config.availableSize - config.headerSize),
                        MAX_CONFIG_BYTES).array();
                if (found == null) found = new AvcReference(offset, record);
                else if (!Arrays.equals(found.record, record))
                    throw new IOException("Reference contains multiple different AVC configurations");
            }
        }
        if (found == null) throw new IOException("Reference has no AVC sample configuration");
        return found;
    }

    /** A batch retains only the exact avcC payload, then validates it again in the worker. */
    public static AvcReference readRecord(FileChannel input) throws IOException {
        long size = input.size();
        if (size < 7 || size > MAX_CONFIG_BYTES) throw malformed();
        return new AvcReference(0, read(input, 0, (int)size, size).array());
    }

    public byte[] configurationRecord() { return record.clone(); }

    private static IsoBmffScan.Report scan(FileChannel input, long begin, long end, BooleanSupplier stop)
            throws IOException {
        IsoBmffScan.Report report = IsoBmffScan.scan(input, begin, end, MAX_BOXES, stop);
        if (report.stop != IsoBmffScan.Stop.EOF) throw new IOException("Reference box scan stopped at " + report.stop);
        return report;
    }

    private static IsoBmffScan.Report children(FileChannel input, IsoBmffScan.Box parent, int skip,
            BooleanSupplier stop) throws IOException {
        if (parent.availableSize - parent.headerSize < skip) throw malformed();
        return scan(input, parent.offset + parent.headerSize + skip, parent.offset + parent.availableSize, stop);
    }

    private static IsoBmffScan.Box unique(IsoBmffScan.Report boxes, String type) throws IOException {
        IsoBmffScan.Box selected = null;
        for (IsoBmffScan.Box box : boxes.boxes) {
            if (!box.type.equals(type)) continue;
            if (selected != null) throw new IOException("Ambiguous reference " + type + " box");
            selected = box;
        }
        return selected;
    }

    static ByteBuffer read(FileChannel input, long offset, int bytes, long available) throws IOException {
        if (bytes > available) throw malformed();
        ByteBuffer buffer = ByteBuffer.allocate(bytes);
        while (buffer.hasRemaining()) {
            if (input.read(buffer, offset + buffer.position()) <= 0) throw new EOFException("AVC source shortened");
        }
        buffer.flip();
        return buffer;
    }

    private static byte[] unit(ByteBuffer data, int type) throws IOException {
        if (data.remaining() < 2) throw malformed();
        int length = Short.toUnsignedInt(data.getShort());
        if (length < 2 || length > data.remaining()) throw malformed();
        byte[] unit = new byte[length];
        data.get(unit);
        if ((unit[0] & 0x9f) != type || (unit[0] & 0x60) == 0) throw malformed();
        return unit;
    }

    private static void save(byte[][] units, int id, byte[] unit) throws IOException {
        if (id >= units.length || (units[id] != null && !Arrays.equals(units[id], unit))) throw malformed();
        units[id] = unit;
    }

    static IOException malformed() { return new IOException("Invalid AVC parameter or slice header"); }

    /** Reads only the bounded Exp-Golomb fields needed to link a slice to its PPS. */
    static final class Bits {
        private final byte[] ebsp;
        private int index, current, bits, zeroBytes;

        Bits(byte[] ebsp, int offset) { this.ebsp = ebsp; index = offset; }

        int ue() throws IOException {
            int leading = 0;
            while (bit() == 0) if (++leading > 24) throw malformed();
            int value = 1;
            for (int i = 0; i < leading; i++) value = (value << 1) | bit();
            return value - 1;
        }

        private int bit() throws IOException {
            if (bits == 0) {
                if (index == ebsp.length) throw malformed();
                current = ebsp[index++] & 255;
                if (zeroBytes == 2 && current == 3) {
                    if (index == ebsp.length || (ebsp[index] & 255) > 3) throw malformed();
                    current = ebsp[index++] & 255;
                    zeroBytes = 0;
                }
                zeroBytes = current == 0 ? zeroBytes + 1 : 0;
                bits = 8;
            }
            return (current >>> --bits) & 1;
        }
    }
}
