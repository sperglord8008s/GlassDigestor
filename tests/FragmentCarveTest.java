// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import org.diemobile.recovery.FragmentLayout;
import org.diemobile.recovery.IsoBmffScan;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.ZipFile;

public final class FragmentCarveTest {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        Path original = root.resolve("green.mp4");
        try (InputSnapshot damaged = snapshot(root, "corrupt-fragments.mp4");
                FileChannel input = FileChannel.open(damaged.file.toPath())) {
            IsoBmffScan.Report structure = IsoBmffScan.scan(input, 32, () -> false);
            long prefix = FragmentLayout.initializationLength(input, structure, () -> false);
            JSONObject carve = new JSONObject(RecoveryProbe.fragments(input, prefix, damaged.size - prefix,
                    () -> false));
            JSONArray pairs = carve.getJSONArray("pairs");
            require(structure.stop != IsoBmffScan.Stop.EOF && prefix > 0 && pairs.length() == 2, carve);
            require(carve.getInt("rejectedAnchors") == 1 && carve.getString("stop").equals("RANGE_END"), carve);
            JSONObject tail = pairs.getJSONObject(1);
            require(tail.getLong("mdatBytes") < tail.getLong("declaredMdatBytes")
                    && tail.getLong("mdatBytes") < tail.getLong("observedMdatBytes")
                    && tail.getInt("samples") == 5, tail);
            PreparedExport export = RecoveryCarveExport.prepare(root.toFile(), damaged, damaged, prefix, carve,
                    () -> false);
            try (ZipFile zip = new ZipFile(export.file)) {
                byte[] recovered = zip.getInputStream(zip.getEntry("salvaged-fragments.mp4")).readAllBytes();
                require(Arrays.equals(Files.readAllBytes(original), recovered), "Unexpected derivative bytes");
                Files.write(root.resolve("carved.mp4"), recovered);
                JSONObject manifest = new JSONObject(new String(zip.getInputStream(zip.getEntry("provenance.json"))
                        .readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                JSONArray copied = manifest.getJSONArray("copiedPairs");
                require(copied.length() == 2 && copied.getJSONObject(0).getInt("rewrittenMdatHeaderBytes") == 0
                        && copied.getJSONObject(1).getInt("rewrittenMdatHeaderBytes") == 8, manifest);
            } finally {
                export.discard();
            }
        }
        try (FileChannel truncated = FileChannel.open(root.resolve("missing-sample.mp4"))) {
            JSONObject carve = new JSONObject(RecoveryProbe.fragments(truncated, 0, truncated.size(), () -> false));
            require(carve.getJSONArray("pairs").length() == 1 && carve.getInt("rejectedAnchors") == 1, carve);
        }
        try (FileChannel invalid = FileChannel.open(root.resolve("invalid.bin"))) {
            JSONObject carve = new JSONObject(RecoveryProbe.fragments(invalid, 0, invalid.size(), () -> false));
            require(carve.getJSONArray("pairs").length() == 1 && carve.getInt("rejectedAnchors") == 1, carve);
        }
    }

    private static InputSnapshot snapshot(Path root, String name) throws Exception {
        File input = root.resolve(name).toFile();
        return InputSnapshot.acquire(input, root.toFile(), input.length(), () -> false);
    }

    private static void require(boolean condition, Object detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
