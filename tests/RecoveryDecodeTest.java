// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.FileDescriptor;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class RecoveryDecodeTest {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        require(RecoveryDecodeEngine.AVAILABLE, RecoveryDecodeEngine.ERROR);
        Field descriptor = FileDescriptor.class.getDeclaredField("fd");
        descriptor.setAccessible(true);
        for (String kind : new String[]{"h264", "aac"}) {
            boolean audio = kind.equals("aac");
            byte[] original = Files.readAllBytes(root.resolve("source." + kind));
            JSONArray frames = new JSONObject(Files.readString(root.resolve(kind + "-frames.json")))
                    .getJSONArray("frames");
            require(frames.length() > 1, "Empty independent decode fixture");
            Path container = root.resolve(kind + "-ranges.bin");
            // The same valid stream follows the selected range, so consuming beyond it would
            // change the frame count or make a truncated selection look decodable.
            int start = 61;
            byte[] source = new byte[start + 2 * original.length];
            Arrays.fill(source, 0, start, (byte)0x5a);
            System.arraycopy(original, 0, source, start, original.length);
            System.arraycopy(original, 0, source, start + original.length, original.length);
            Files.write(container, source);
            try (RandomAccessFile input = new RandomAccessFile(container.toFile(), "r")) {
                input.seek(9);
                int fd = descriptor.getInt(input.getFD());
                JSONObject report = decode(fd, start, original.length, audio);
                require(report.getBoolean("ok") && report.getString("decodeStatus").equals("complete"), report);
                require(report.getInt("sourceOffset") == start && report.getInt("sourceBytes") == original.length, report);
                require(report.getInt("frames") == frames.length() && report.getInt("packetBytes") == original.length, report);
                if (audio) {
                    long samples = 0;
                    for (int i = 0; i < frames.length(); i++) samples += frames.getJSONObject(i).getLong("nb_samples");
                    require(report.getLong("audioSamplesPerChannel") == samples
                            && report.getInt("initialSampleRateHz") == 48000 && report.getInt("initialChannelCount") == 1, report);
                    JSONObject partial = decode(fd, start, original.length - 8, true);
                    require(!partial.getBoolean("ok") && partial.getString("decodeStatus").equals("partial")
                            && partial.getInt("frames") > 0 && partial.getInt("frames") < frames.length(), partial);
                } else {
                    JSONObject first = frames.getJSONObject(0);
                    require(report.getInt("initialWidth") == first.getInt("width")
                            && report.getInt("initialHeight") == first.getInt("height"), report);
                }
                JSONObject wrongFormat = decode(fd, start, original.length, !audio);
                require(!wrongFormat.getBoolean("ok") && wrongFormat.getInt("frames") == 0, wrongFormat);
                require(!decode(fd, Long.MAX_VALUE, 3, audio).getBoolean("ok"), "Invalid physical offset accepted");
                require(input.getFilePointer() == 9 && input.read() == 0x5a, "Decoder altered the caller's fd");
            }
            try (RandomAccessFile input = new RandomAccessFile(container.toFile(), "rw")) {
                int fd = descriptor.getInt(input.getFD());
                require(!decode(fd, start, original.length, audio).getBoolean("ok"), "Writable input fd accepted");
            }
            require(Arrays.equals(source, Files.readAllBytes(container)), "Source bytes changed");
        }

        try (RandomAccessFile sparse = new RandomAccessFile(root.resolve("budget.bin").toFile(), "rw")) {
            sparse.setLength(RecoveryDecodeEngine.MAX_INPUT_BYTES + 1);
        }
        try (RandomAccessFile sparse = new RandomAccessFile(root.resolve("budget.bin").toFile(), "r")) {
            JSONObject limited = decode(descriptor.getInt(sparse.getFD()), 0, sparse.length(), false);
            require(!limited.getBoolean("ok") && limited.getLong("readBytes") == 0, limited);
        }
        System.out.println("Recovery decode JNI passed exact ranges, host FFprobe frame/sample counts, partial AAC, and FD bounds.");
    }

    private static JSONObject decode(int fd, long offset, long bytes, boolean audio) throws Exception {
        return new JSONObject(RecoveryDecodeEngine.decodeFd(fd, offset, bytes, audio));
    }

    private static void require(boolean condition, Object detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
