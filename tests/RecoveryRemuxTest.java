// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import org.json.JSONObject;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class RecoveryRemuxTest {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        require(RecoveryDecodeEngine.AVAILABLE, RecoveryDecodeEngine.ERROR);
        Field fd = FileDescriptor.class.getDeclaredField("fd");
        fd.setAccessible(true);
        for (String fixture : new String[]{"regular", "fragmented"}) {
            byte[] original = Files.readAllBytes(root.resolve(fixture + ".mp4"));
            int offset = 47;
            byte[] wrapped = new byte[original.length + offset + 21];
            Arrays.fill(wrapped, (byte)0x5a);
            System.arraycopy(original, 0, wrapped, offset, original.length);
            Path source = root.resolve(fixture + ".bin");
            Files.write(source, wrapped);
            try (RandomAccessFile input = new RandomAccessFile(source.toFile(), "r")) {
                input.seek(9);
                int sourceFd = fd.getInt(input.getFD());
                JSONObject full = run(fd, sourceFd, root.resolve(fixture + "-rebuilt.mp4"), offset, original.length);
                require(full.getBoolean("ok") && full.getString("remuxStatus").equals("complete")
                        && full.getInt("tracks") == 2 && full.getInt("videoPackets") == 24, full);
                if (fixture.equals("regular")) {
                    JSONObject partial = run(fd, sourceFd, root.resolve("partial.mp4"), offset, original.length * 2L / 3);
                    require(partial.getBoolean("ok") && partial.getString("remuxStatus").equals("partial")
                            && partial.getInt("videoPackets") > 0 && partial.getInt("videoPackets") < 24, partial);
                    JSONObject invalid = run(fd, sourceFd, root.resolve("invalid.mp4"), offset, 48);
                    require(!invalid.getBoolean("ok") && invalid.getLong("outputBytes") == 0, invalid);
                }
                Path occupied = root.resolve("occupied.bin");
                try (FileOutputStream sink = new FileOutputStream(occupied.toFile())) {
                    sink.write(0x33);
                    JSONObject refused = new JSONObject(RecoveryDecodeEngine.remuxMp4Fd(sourceFd,
                            fd.getInt(sink.getFD()), offset, original.length));
                    require(!refused.getBoolean("ok") && refused.getString("failureStage").equals("output"), refused);
                }
                require(Arrays.equals(Files.readAllBytes(occupied), new byte[]{0x33}), "Output refusal changed bytes");
                require(input.getFilePointer() == 9 && input.read() == 0x5a, "Source fd position changed");
            }
            require(Arrays.equals(Files.readAllBytes(source), wrapped), "Source was modified");
        }
    }

    private static JSONObject run(Field fd, int input, Path destination, long offset, long length) throws Exception {
        JSONObject result;
        try (FileOutputStream output = new FileOutputStream(destination.toFile())) {
            result = new JSONObject(RecoveryDecodeEngine.remuxMp4Fd(input, fd.getInt(output.getFD()), offset, length));
            require(output.getChannel().position() == 0, "Output fd position changed");
        }
        require(result.getLong("sourceOffset") == offset && result.getLong("sourceBytes") == length, result);
        if (result.getBoolean("ok")) require(result.getLong("outputBytes") == Files.size(destination), result);
        return result;
    }

    private static void require(boolean condition, Object detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
