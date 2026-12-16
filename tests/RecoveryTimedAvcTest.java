// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import org.diemobile.recovery.AvcReference;
import org.diemobile.recovery.AvcSliceCarve;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.ZipFile;

public final class RecoveryTimedAvcTest {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        require(RecoveryDecodeEngine.AVAILABLE, RecoveryDecodeEngine.ERROR);
        for (String name : new String[]{"interleaved", "fractional", "no-b"}) {
            Path source = root.resolve(name + ".bin");
            Path ref = root.resolve(name + "-ref.mp4");
            Path raw = root.resolve(name + ".h264");
            Path mp4 = root.resolve(name + "-timed.mp4");
            FileRange range = new FileRange(Files.size(source), 7, Files.size(source) - 7);
            JSONObject scan;
            try (FileChannel input = FileChannel.open(source);
                    FileChannel reference = FileChannel.open(ref);
                    FileOutputStream sink = new FileOutputStream(raw.toFile())) {
                scan = new JSONObject(RecoveryProbe.avcPayload(input, reference, sink,
                        range.offset, range.length, true, () -> false));
                require(input.position() == 0 && reference.position() == 0, "Source position changed");
            }
            require(scan.getBoolean("ok") && scan.getString("stop").equals("RANGE_END")
                    && scan.getLong("skippedBytes") > 1000 && scan.getJSONArray("spans").length() > 3, scan);
            RecoveryAvcExport.validate(scan, range, raw.toFile(), true);
            JSONArray spans = scan.getJSONArray("spans");
            byte[] damaged = Files.readAllBytes(source), recovered = Files.readAllBytes(raw);
            for (int i = 0; i < spans.length(); i++) {
                JSONObject span = spans.getJSONObject(i);
                int in = span.getInt("offset"), out = span.getInt("outputOffset");
                int end = in + span.getInt("length");
                for (int j = 0; j < span.getInt("units"); j++) {
                    int n = ByteBuffer.wrap(damaged, in, 4).getInt();
                    require(ByteBuffer.wrap(recovered, out, 4).getInt() == 1 && n >= 2 && n <= end - in - 4
                            && Arrays.equals(damaged, in + 4, in + 4 + n, recovered, out + 4, out + 4 + n),
                            "Slice bytes differ from recorded span");
                    in += 4 + n;
                    out += 4 + n;
                }
                require(in == end, "Source span was not fully consumed");
            }
            int prefix = scan.getInt("referencePrefixBytes");
            JSONObject decode = run(raw, mp4, prefix, 0, false);
            JSONObject timed = decode.getJSONObject("timedMp4");
            require(decode.getBoolean("ok") && timed.getBoolean("ok")
                    && timed.getLong("outputBytes") == Files.size(mp4)
                    && timed.getString("rateSource").equals("avc-sps")
                    && timed.getInt("fpsNumerator") == (name.equals("fractional") ? 30000 : 8)
                    && timed.getInt("fpsDenominator") == (name.equals("fractional") ? 1001 : 1), decode);
            require(name.equals("no-b") == (timed.getInt("reorderedPackets") == 0), decode);
            scan.put("strictDecode", decode);
            checkZip(root, raw, mp4, scan, true);
            if (!name.equals("interleaved")) continue;
            JSONObject manual = run(raw, root.resolve("manual.mp4"), prefix, 12, false);
            require(manual.getJSONObject("timedMp4").getBoolean("ok")
                    && manual.getJSONObject("timedMp4").getString("rateSource").equals("manual"), manual);
            Path invalid = root.resolve("invalid-timing.mp4");
            for (int rate : new int[]{-1, 241}) {
                JSONObject refused = run(raw, invalid, prefix, rate, false);
                require(refused.getBoolean("ok") && !refused.getJSONObject("timedMp4").getBoolean("ok")
                        && Files.size(invalid) == 0, refused);
            }
            JSONObject wrongPrefix = run(raw, invalid, prefix - 1, 0, false);
            require(!wrongPrefix.getJSONObject("timedMp4").getBoolean("ok"), wrongPrefix);
            JSONObject occupied = run(raw, invalid, prefix, 0, true);
            require(occupied.getBoolean("ok") && !occupied.getJSONObject("timedMp4").getBoolean("ok")
                    && Arrays.equals(Files.readAllBytes(invalid), new byte[]{12}), occupied);
            scan.put("strictDecode", occupied);
            checkZip(root, raw, invalid, scan, false);
            spans.getJSONObject(0).put("offset", -1);
            try {
                RecoveryAvcExport.validate(scan, range, raw.toFile(), true);
                throw new AssertionError("Forged span was accepted");
            } catch (IOException expected) { /* rejected */ }
            negativeCases(root, ref, recovered, prefix);
        }
    }

    private static void negativeCases(Path root, Path ref, byte[] original, int prefix) throws Exception {
        Path synthetic = root.resolve("boundary.bin");
        // A non-IDR cannot anchor. Reject an invalid escape and resume on an IDR crossing a block seam.
        ByteBuffer bytes = ByteBuffer.allocate(65534 + 6 + 17);
        bytes.putInt(2).put((byte)0x41).put((byte)0xb8);
        bytes.putInt(6).put((byte)0x65).put((byte)0xb8).putInt(1);
        bytes.position(65534);
        bytes.putInt(2).put((byte)0x65).put((byte)0xb8).putInt(3500).put((byte)0x41).put((byte)0xb8);
        Files.write(synthetic, bytes.array());
        try (FileChannel reference = FileChannel.open(ref); FileChannel input = FileChannel.open(synthetic)) {
            AvcReference config = AvcReference.read(reference, () -> false);
            AvcSliceCarve.Report stopped = AvcSliceCarve.carve(input, 0, input.size(), config,
                    new ByteArrayOutputStream(), () -> true);
            require(stopped.stop == AvcSliceCarve.Stop.INTERRUPTED && stopped.outputBytes == 0, stopped.stop);
            AvcSliceCarve.Report noIdr = AvcSliceCarve.carve(input, 0, 65534, config,
                    new ByteArrayOutputStream(), () -> false);
            require(noIdr.spans.isEmpty() && noIdr.outputBytes == 0, noIdr.spans);
            AvcSliceCarve.Report one = AvcSliceCarve.carve(input, 0, input.size(), config,
                    new ByteArrayOutputStream(), () -> false);
            require(one.units == 1 && one.spans.get(0).offset == 65534 && one.outputBytes == prefix + 6, one.spans);
        }
        Path broken = root.resolve("invalid.h264");
        Files.write(broken, Arrays.copyOf(original, prefix + 9));
        JSONObject failure = run(broken, root.resolve("failed.mp4"), prefix, 8, false);
        require(!failure.getBoolean("ok") && !failure.getJSONObject("timedMp4").getBoolean("ok"), failure);
    }

    private static JSONObject run(Path input, Path output, int prefix, int fps, boolean occupied) throws Exception {
        Field fd = FileDescriptor.class.getDeclaredField("fd");
        fd.setAccessible(true);
        try (RandomAccessFile source = new RandomAccessFile(input.toFile(), "r");
                FileOutputStream sink = new FileOutputStream(output.toFile())) {
            if (occupied) sink.write(12);
            source.seek(3);
            JSONObject report = new JSONObject(RecoveryDecodeEngine.timedAvcFd(fd.getInt(source.getFD()),
                    fd.getInt(sink.getFD()), source.length(), prefix, fps));
            require(source.getFilePointer() == 3 && sink.getChannel().position() == (occupied ? 1 : 0), report);
            return report;
        }
    }

    private static void checkZip(Path root, Path raw, Path mp4, JSONObject result, boolean include) throws Exception {
        PreparedExport staged = RecoveryAvcExport.prepare(root.toFile(), raw.toFile(), mp4.toFile(), result, () -> false);
        try (ZipFile zip = new ZipFile(staged.file)) {
            require(Arrays.equals(zip.getInputStream(zip.getEntry("recovered.h264")).readAllBytes(),
                    Files.readAllBytes(raw)), "Raw output missing");
            require((zip.getEntry("estimated-timing.mp4") != null) == include, "Unexpected MP4 inclusion");
            if (include) require(Arrays.equals(zip.getInputStream(zip.getEntry("estimated-timing.mp4")).readAllBytes(),
                    Files.readAllBytes(mp4)), "Timed output changed");
            JSONObject manifest = new JSONObject(new String(zip.getInputStream(zip.getEntry("provenance.json"))
                    .readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            require(manifest.getBoolean("includesEstimatedMp4") == include && !manifest.getBoolean("audioIncluded")
                    && !manifest.getBoolean("originalTimestampsRecovered"), manifest);
        } finally {
            staged.discard();
        }
    }

    private static void require(boolean condition, Object detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
