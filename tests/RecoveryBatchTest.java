// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

/** Drives the actual serial scheduler and JNI with small, distinct documents instead of SAF. */
public final class RecoveryBatchTest implements RecoveryBatch.Engine, RecoveryBatch.Destination {
    private final Path scratch, outputs;
    private final byte[] damaged, reference;
    private final Field fd = FileDescriptor.class.getDeclaredField("fd");
    private final Set<String> visited = new HashSet<>(), completed = new HashSet<>(), sourceIds = new HashSet<>();
    private final Set<String> referenceIds = new HashSet<>(), paths = new HashSet<>();
    private final boolean failures;
    private int searches, contiguous, timed, gallery, remuxes, stopAfter;

    private RecoveryBatchTest(Path root, String folder, boolean failures) throws Exception {
        this.failures = failures;
        scratch = Files.createDirectory(root.resolve(folder + "-scratch"));
        outputs = Files.createDirectory(root.resolve(folder));
        reference = Files.readAllBytes(root.resolve("batch-ref.mp4"));
        byte[] original = Files.readAllBytes(root.resolve("batch-original.mp4"));
        ByteBuffer media = ByteBuffer.wrap(original);
        int at = 0;
        while (media.getInt(at + 4) != 0x6d6f6f76) at += media.getInt(at);
        damaged = java.util.Arrays.copyOf(original, at);
        fd.setAccessible(true);
    }

    @Override public InputSnapshot open(boolean ref, int index) throws Exception {
        if (failures && index == 1) throw new IOException("Unreadable fixture");
        byte[] file = ref ? reference : damaged;
        // Valid top-level free boxes make every document's identity distinct.
        ByteBuffer input = ByteBuffer.allocate(file.length + 12).put(file).putInt(12).putInt(0x66726565).putInt(index);
        return InputSnapshot.acquire(new ByteArrayInputStream(input.array()), scratch.toFile(),
                RecoveryBatch.MAX_INPUT, () -> false);
    }

    @Override public JSONObject analyze(boolean ref, int index, InputSnapshot snapshot) throws Exception {
        try (FileChannel input = FileChannel.open(snapshot.file.toPath())) {
            (ref ? referenceIds : sourceIds).add(snapshot.sha256);
            return new JSONObject().put("name", "../same.mp4").put("size", snapshot.size)
                    .put("sha256", snapshot.sha256).put("structure",
                            new JSONObject(RecoveryProbe.scan(input, 64, () -> false)));
        }
    }

    @Override public JSONObject process(RecoveryBatch.Task task, File input, FileRange range,
            File config, File output, int prefix) throws Exception {
        try (FileInputStream source = new FileInputStream(input);
                FileOutputStream sink = output == null ? null : new FileOutputStream(output)) {
            FileChannel channel = source.getChannel();
            switch (task) {
                case REMUX:
                    remuxes++;
                    return new JSONObject(RecoveryDecodeEngine.remuxMp4Fd(fd.getInt(source.getFD()),
                            fd.getInt(sink.getFD()), range.offset, range.length));
                case FRAGMENTS:
                    return new JSONObject(RecoveryProbe.fragments(channel, range.offset, range.length, () -> false));
                case ADTS:
                    return new JSONObject(RecoveryProbe.adts(channel, range.offset, range.length, 2, () -> false));
                case ANNEX_B:
                    return new JSONObject(RecoveryProbe.avc(channel, range.offset, range.length, () -> false));
                case DECODE_AUDIO: case DECODE_VIDEO:
                    return new JSONObject(RecoveryDecodeEngine.decodeFd(fd.getInt(source.getFD()),
                            range.offset, range.length, task == RecoveryBatch.Task.DECODE_AUDIO));
                case CONTIGUOUS: case SEARCH:
                    boolean search = task == RecoveryBatch.Task.SEARCH;
                    if (search) searches++;
                    else contiguous++;
                    if (failures && contiguous == 1 && !search) throw new IOException("One engine failed");
                    try (FileChannel ref = FileChannel.open(config.toPath())) {
                        return new JSONObject(RecoveryProbe.avcPayload(channel, ref, sink, range.offset,
                                range.length, search, true, () -> false));
                    }
                case TIMED:
                    timed++;
                    JSONObject result = new JSONObject(RecoveryDecodeEngine.timedAvcFd(fd.getInt(source.getFD()),
                            fd.getInt(sink.getFD()), range.length, prefix, 0));
                    require(result.getJSONObject("timedMp4").getBoolean("ok"), result);
                    return result;
                default: throw new AssertionError(task);
            }
        }
    }

    @Override public JSONObject gallery(InputSnapshot input, FileRange range, RecoveryBatch.Hit hit) throws Exception {
        gallery++;
        return new JSONObject().put("status", "Gallery transport covered separately");
    }

    @Override public void record(JSONObject event) throws Exception {
        String key = event.optInt("source") + "/" + event.optInt("reference");
        JSONObject details = event.getJSONObject("details");
        switch (event.getString("event")) {
            case "pair": require(visited.add(key), event); break;
            case "pair-finished": require(completed.add(key), event); break;
            case "file":
                require(paths.contains(details.getString("path")), event);
                break;
            case "error": require(failures, event); break;
            case "contiguous-avc": case "search-avc":
                require(details.getLong("referenceConfigOffset") > 0 && details.getBoolean("ok"), details);
                break;
        }
    }

    @Override public String save(int source, String name, File input, FileRange range) throws Exception {
        String file = source + "-" + name;
        require(!name.contains("/") && paths.add(file), file);
        try (FileOutputStream sink = new FileOutputStream(outputs.resolve(file).toFile())) {
            RangeAnalysis.copy(input, range, sink, () -> false);
        }
        return file;
    }

    @Override public void progress(String message, int done, int total) {
        require(done >= 0 && done <= total, message);
    }

    private JSONObject run(int rows, int columns) throws Exception {
        JSONObject summary = new RecoveryBatch(this, this, scratch.toFile(),
                () -> stopAfter > 0 && completed.size() >= stopAfter).run(rows, columns);
        require(scratch.toFile().list().length == 0, "Scratch files leaked");
        require(summary.getInt("plannedPairs") == rows * columns, summary);
        return summary;
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        RecoveryBatchTest matrix = new RecoveryBatchTest(root, "batch-results", false);
        JSONObject full = matrix.run(50, 50);
        require(matrix.visited.size() == 2500 && matrix.completed.equals(matrix.visited)
                && matrix.sourceIds.size() == 50 && matrix.referenceIds.size() == 50
                && full.getInt("checkedPairs") == 2500 && full.getInt("errors") == 0
                && matrix.remuxes == 50 && matrix.gallery == 50 && matrix.contiguous == 2500
                && matrix.searches == 2500 && matrix.timed == 5000 && full.getInt("duplicates") >= 9800, full);
        System.out.println("50 x 50 AVC trial matrix with real JNI timing: " + full);
        RecoveryBatchTest broken = new RecoveryBatchTest(root, "failures", true);
        JSONObject mixed = broken.run(3, 3);
        require(broken.visited.size() == 9 && mixed.getInt("unavailablePairs") == 5
                && mixed.getInt("checkedPairs") == 4 && mixed.getInt("errors") == 3
                && broken.searches == 4 && broken.timed == 7, mixed);
        RecoveryBatchTest cancel = new RecoveryBatchTest(root, "cancelled", false);
        cancel.stopAfter = 3;
        JSONObject cancelled = cancel.run(3, 3);
        require(cancelled.getString("status").equals("cancelled") && cancelled.getInt("checkedPairs") == 3
                && cancelled.getInt("files") > 0, cancelled);
        RecoveryBatchTest solo = new RecoveryBatchTest(root, "standalone", false);
        JSONObject standalone = solo.run(2, 0);
        require(solo.remuxes == 2 && solo.gallery == 2 && standalone.getInt("files") >= 2, standalone);
    }

    private static void require(boolean condition, Object detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
