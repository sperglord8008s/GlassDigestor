// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import org.diemobile.recovery.FragmentLayout;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Checkpoints ranked fragment trials and retains only the initialization bytes needed to replay them. */
final class RecoveryFragmentTrials {
    private static final long PAYLOAD_BUDGET = FileRange.MAX_OPERATION_BYTES - 65536;

    interface ReferenceInput { InputSnapshot acquire(int index, long size) throws Exception; }
    interface Save { void checkpoint() throws Exception; }

    static JSONObject plan(InputSnapshot source, List<Integer> order) throws Exception {
        return new JSONObject().put("strategy", "prepend-fragment-initialization")
                .put("schemaVersion", 1).put("syntheticRestoration", false)
                .put("planId", UUID.randomUUID().toString())
                .put("sourceSha256", source.sha256).put("sourceBytes", source.size)
                .put("outputBudgetBytes", FileRange.MAX_OPERATION_BYTES)
                .put("plannedReferenceIndices", new JSONArray(order))
                .put("trialOrder", new JSONArray());
    }

    static long initializationBytes(JSONObject reference) {
        JSONObject structure = reference.optJSONObject("structure");
        return structure == null ? 0 : structure.optLong("initializationBytes");
    }

    static void run(File root, JSONObject plan, InputSnapshot source, JSONArray references,
            ReferenceInput inputs, Save save, BooleanSupplier cancelled) throws Exception {
        File directory = directory(root, plan, source);
        JSONArray outcomes = plan.getJSONArray("trialOrder");
        JSONArray order = plan.getJSONArray("plannedReferenceIndices");
        Map<String, String> entries = new HashMap<>();
        long remaining = PAYLOAD_BUDGET;
        for (int i = 0; i < outcomes.length(); i++) {
            JSONObject outcome = outcomes.getJSONObject(i);
            if (outcome.getString("status").equals("written")) {
                entries.put(outcome.getString("initializationSha256"), outcome.getString("entry"));
                remaining -= source.size + prefixBytes(outcome);
            }
        }
        for (int i = outcomes.length(); i < order.length(); i++) {
            EvidenceRows.check(cancelled);
            int index = order.getInt(i);
            JSONObject outcome = trial(root, directory, source, references.getJSONObject(index),
                    index, remaining, entries, inputs, cancelled);
            outcomes.put(outcome);
            try {
                save.checkpoint();
            } catch (Exception failure) {
                outcomes.remove(i);
                // A crash here can leave a hash-addressed prefix. A retry can reuse it.
                throw failure;
            }
            if (outcome.getString("status").equals("written")) {
                entries.put(outcome.getString("initializationSha256"), outcome.getString("entry"));
                remaining -= source.size + prefixBytes(outcome);
            }
        }
    }

    private static JSONObject trial(File root, File directory, InputSnapshot source, JSONObject reference,
            int index, long remaining, Map<String, String> entries, ReferenceInput inputs,
            BooleanSupplier cancelled) throws Exception {
        JSONObject outcome = new JSONObject().put("referenceIndex", index)
                .put("referenceSha256", reference.opt("sha256"));
        long prefix = initializationBytes(reference);
        if (prefix <= 0) return outcome.put("status", "no-supported-initialization");
        if (prefix > PAYLOAD_BUDGET - source.size) return outcome.put("status", "output-too-large");
        boolean captured = false;
        try (InputSnapshot input = inputs.acquire(index, reference.getLong("size"))) {
            if (input.size != reference.getLong("size") || !input.sha256.equals(reference.getString("sha256")))
                throw new IOException("Reference changed since analysis");
            FileRange range = new FileRange(input.size, 0, prefix);
            String hash = RangeAnalysis.inspect(input.file, range, cancelled).sha256;
            captured = true;
            String previous = entries.get(hash);
            if (previous == null) {
                if (prefix + source.size > remaining) return outcome.put("status", "output-budget-exhausted");
                if (!savePrefix(root, directory, hash, input.file, range, cancelled))
                    return outcome.put("status", "storage-budget-exhausted");
            }
            return outcome.put("status", previous == null ? "written" : "identical-output")
                    .put("entry", previous == null ? "trial-reference-" + (index + 1) + ".mp4" : previous)
                    .put("decodeStatus", "unverified").put("initializationSha256", hash)
                    .put("ranges", new JSONArray()
                            .put(range("reference-initialization-hypothesis", input.sha256, prefix, 0))
                            .put(range("exact-damaged-source-bytes", source.sha256, source.size, prefix)));
        } catch (Exception error) {
            EvidenceRows.check(cancelled);
            if (captured) throw error;
            return outcome.put("status", "reference-error")
                    .put("error", error.getClass().getSimpleName() + ": " + error.getMessage());
        }
    }

    private static boolean savePrefix(File root, File directory, String hash, File input,
            FileRange range, BooleanSupplier cancelled) throws Exception {
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create fragment trial storage");
        File prefix = prefix(directory, hash);
        if (prefix.isFile()) {
            verify(prefix, range.length, hash, cancelled);
            return true;
        }
        if (range.length > PAYLOAD_BUDGET - storedBytes(root)) return false;
        File staging = new File(directory, "pending-prefix");
        try {
            try (FileOutputStream output = new FileOutputStream(staging)) {
                RangeAnalysis.copy(input, range, output, cancelled);
                output.getFD().sync();
            }
            EvidenceRows.check(cancelled);
            Files.move(staging.toPath(), prefix.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(staging.toPath());
        }
        return true;
    }

    static PreparedExport export(File staging, File root, JSONObject plan,
            InputSnapshot source, BooleanSupplier cancelled) throws Exception {
        File directory = directory(root, plan, source);
        source.checkIdentity(cancelled);
        return PreparedExport.streamBytes(staging, "glass-recover-fragment-trials.zip", "application/zip", out -> {
            try (ZipOutputStream zip = new ZipOutputStream(out)) {
                zip.setLevel(java.util.zip.Deflater.NO_COMPRESSION);
                JSONArray outcomes = plan.getJSONArray("trialOrder");
                for (int i = 0; i < outcomes.length(); i++) {
                    JSONObject outcome = outcomes.getJSONObject(i);
                    if (!outcome.getString("status").equals("written")) continue;
                    String hash = outcome.getString("initializationSha256");
                    long bytes = prefixBytes(outcome);
                    File prefix = prefix(directory, hash);
                    verify(prefix, bytes, hash, cancelled);
                    zip.putNextEntry(new ZipEntry(outcome.getString("entry")));
                    try (FileInputStream init = new FileInputStream(prefix);
                            FileInputStream fragments = new FileInputStream(source.file)) {
                        FragmentLayout.writeTrial(init.getChannel(), bytes, bytes,
                                fragments.getChannel(), source.size, zip, cancelled);
                    }
                    zip.closeEntry();
                }
                zip.putNextEntry(new ZipEntry("provenance.json"));
                zip.write(plan.toString(2).getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }, cancelled);
    }

    private static JSONObject range(String origin, String hash, long bytes, long outputOffset) throws Exception {
        return new JSONObject().put("origin", origin).put("sha256", hash).put("sourceOffset", 0)
                .put("length", bytes).put("outputOffset", outputOffset);
    }

    private static long prefixBytes(JSONObject outcome) throws Exception {
        return outcome.getJSONArray("ranges").getJSONObject(0).getLong("length");
    }

    private static File directory(File root, JSONObject plan, InputSnapshot source) throws Exception {
        String id = plan.getString("planId");
        if (!UUID.fromString(id).toString().equals(id) || source.size != plan.getLong("sourceBytes")
                || !source.sha256.equals(plan.getString("sourceSha256")))
            throw new IOException("Fragment trial plan does not belong to the captured source");
        return new File(root, id);
    }

    private static File prefix(File directory, String hash) throws IOException {
        if (!hash.matches("[0-9a-f]{64}")) throw new IOException("Invalid fragment initialization digest");
        return new File(directory, hash + ".prefix");
    }

    private static void verify(File prefix, long bytes, String hash, BooleanSupplier cancelled) throws Exception {
        if (!prefix.isFile() || !hash.equals(RangeAnalysis.inspect(prefix,
                new FileRange(bytes, 0, bytes), cancelled).sha256))
            throw new IOException("Saved fragment initialization is missing or changed");
    }

    private static long storedBytes(File root) throws IOException {
        long bytes = 0;
        for (File directory : children(root)) {
            Files.deleteIfExists(new File(directory, "pending-prefix").toPath());
            for (File file : children(directory)) bytes += file.length();
        }
        return bytes;
    }

    static void clear(File root) throws IOException {
        if (!root.exists()) return;
        for (File directory : children(root)) {
            for (File file : children(directory)) Files.delete(file.toPath());
            Files.delete(directory.toPath());
        }
        Files.delete(root.toPath());
    }

    private static File[] children(File directory) throws IOException {
        File[] files = directory.listFiles();
        if (files == null) throw new IOException("Cannot read fragment trial storage");
        return files;
    }
}
