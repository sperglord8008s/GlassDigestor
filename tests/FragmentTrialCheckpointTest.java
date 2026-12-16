// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import org.diemobile.recovery.FragmentLayout;
import org.diemobile.recovery.IsoBmffScan;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InterruptedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipFile;

public final class FragmentTrialCheckpointTest {
    public static void main(String[] args) throws Exception {
        Path reference = Path.of(args[0]);
        File sourceFile = new File(args[1]);
        File staging = new File(args[2]);
        byte[] expected = Files.readAllBytes(Path.of(args[3]));
        File storage = new File(staging, "saved-prefixes");
        Path checkpoint = staging.toPath().resolve("saved-trials.json");
        AtomicBoolean cancelled = new AtomicBoolean();
        try (InputSnapshot source = InputSnapshot.acquire(sourceFile, staging, sourceFile.length(), () -> false);
                InputSnapshot ref = InputSnapshot.acquire(reference.toFile(), staging, Files.size(reference), () -> false);
                FileChannel channel = FileChannel.open(reference)) {
            long prefix = FragmentLayout.initializationLength(channel,
                    IsoBmffScan.scan(channel, 32, () -> false), () -> false);
            JSONObject capturedRef = new JSONObject().put("size", ref.size).put("sha256", ref.sha256)
                    .put("structure", new JSONObject().put("initializationBytes", prefix));
            JSONArray references = new JSONArray().put(capturedRef).put(capturedRef).put(new JSONObject());
            JSONObject plan = RecoveryFragmentTrials.plan(source, List.of(0, 1, 2));
            try {
                RecoveryFragmentTrials.run(storage, plan, source, references,
                        (index, size) -> InputSnapshot.acquire(reference.toFile(), staging, size, () -> false),
                        () -> { Files.writeString(checkpoint, plan.toString()); cancelled.set(true); }, cancelled::get);
                throw new AssertionError("Cancelled batch ran another trial");
            } catch (InterruptedIOException expectedCancellation) {
                require(plan.getJSONArray("trialOrder").length() == 1);
            }

            JSONObject restored = new JSONObject(Files.readString(checkpoint));
            require(restored.getJSONArray("trialOrder").getJSONObject(0).getString("status").equals("written"));
            PreparedExport partial = RecoveryFragmentTrials.export(staging, storage, restored, source, () -> false);
            checkExport(partial, expected, 1);

            RecoveryFragmentTrials.run(storage, restored, source, references, (index, size) -> {
                require(index == 1);
                return InputSnapshot.acquire(reference.toFile(), staging, size, () -> false);
            }, () -> Files.writeString(checkpoint, restored.toString()), () -> false);
            JSONArray outcomes = new JSONObject(Files.readString(checkpoint)).getJSONArray("trialOrder");
            require(outcomes.getJSONObject(1).getString("status").equals("identical-output"));
            require(outcomes.getJSONObject(2).getString("status").equals("no-supported-initialization"));
            checkExport(RecoveryFragmentTrials.export(staging, storage, restored, source, () -> false), expected, 3);
        } finally {
            RecoveryFragmentTrials.clear(storage);
        }
    }

    private static void checkExport(PreparedExport export, byte[] expected, int trials) throws Exception {
        try (ZipFile zip = new ZipFile(export.file)) {
            require(zip.size() == 2);
            byte[] media = zip.getInputStream(zip.getEntry("trial-reference-1.mp4")).readAllBytes();
            require(Arrays.equals(expected, media));
            byte[] json = zip.getInputStream(zip.getEntry("provenance.json")).readAllBytes();
            require(new JSONObject(new String(json, java.nio.charset.StandardCharsets.UTF_8))
                    .getJSONArray("trialOrder").length() == trials);
        } finally {
            export.discard();
        }
    }

    private static void require(boolean value) {
        if (!value) throw new AssertionError("Unexpected saved fragment trial outcome or bytes");
    }
}
