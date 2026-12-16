// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import org.diemobile.recovery.AvcSampleRecovery;
import org.diemobile.recovery.FragmentCarve;
import org.diemobile.recovery.FragmentLayout;
import org.diemobile.recovery.ReferencePlan;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Serial all-pairs recovery. Only one full recording and compact reference data stay in scratch. */
final class RecoveryBatch {
    static final int MAX_FILES = 64;
    static final long MAX_INPUT = 8L * 1024 * 1024 * 1024;
    enum Task { REMUX, ADTS, ANNEX_B, DECODE_AUDIO, DECODE_VIDEO, FRAGMENTS, CONTIGUOUS, SEARCH, TIMED }

    interface Hit { void found(FileRange range, String extension, JSONObject origin) throws Exception; }
    interface Engine {
        InputSnapshot open(boolean reference, int index) throws Exception;
        JSONObject analyze(boolean reference, int index, InputSnapshot input) throws Exception;
        JSONObject process(Task task, File input, FileRange range, File config, File output, int prefix) throws Exception;
        JSONObject gallery(InputSnapshot input, FileRange range, Hit hit) throws Exception;
    }
    interface Destination {
        void record(JSONObject event) throws Exception;
        String save(int source, String name, File input, FileRange range) throws Exception;
        void progress(String message, int done, int total);
    }

    private static final class Reference implements AutoCloseable {
        final int index;
        final JSONObject config;
        boolean unavailable;
        PreparedExport avc, init;

        Reference(int index, JSONObject config) {
            this.index = index;
            this.config = config;
        }

        @Override public void close() {
            if (avc != null) avc.discard();
            if (init != null) init.discard();
        }
    }

    private static final class JournalFailure extends IOException {
        JournalFailure(Exception error) { super("Cannot write the batch manifest", error); }
    }

    private final Engine engine;
    private final Destination destination;
    private final File scratch;
    private final BooleanSupplier stop;
    private final List<Reference> references = new ArrayList<>();
    private final List<ReferencePlan.Candidate> candidates = new ArrayList<>();
    private final Map<String, String> outputs = new HashMap<>();
    private int sourceIndex = -1, refIndex = -1, sourceCount, plannedPairs;
    private int pairs, unavailable, files, duplicates, errors, rejected;
    private long outputBytes;

    RecoveryBatch(Engine engine, Destination destination, File scratch, BooleanSupplier stop) {
        this.engine = engine;
        this.destination = destination;
        this.scratch = scratch;
        this.stop = stop;
    }

    JSONObject run(int sources, int examples) throws Exception {
        if (sources < 1 || sources > MAX_FILES || examples < 0 || examples > MAX_FILES)
            throw new IllegalArgumentException("Choose 1–64 damaged documents and up to 64 references");
        sourceCount = sources;
        plannedPairs = sources * examples;
        record("plan", new JSONObject().put("schema", "org.diemobile.glass-recover-batch")
                .put("version", 1).put("damaged", sources).put("references", examples)
                .put("plannedPairs", sources * examples).put("snapshotLimitBytes", MAX_INPUT)
                .put("scanWindowBytes", AvcSampleRecovery.MAX_BYTES).put("indexBase", 1)
                .put("timing", "estimated from AVC configuration").put("syntheticRestoration", false));
        try {
            for (int i = 0; i < examples; i++) {
                EvidenceRows.check(stop);
                refIndex = i;
                destination.progress("Analyzing reference " + (i + 1) + " of " + examples, 0, sources * examples);
                reference(i);
            }
            refIndex = -1;
            for (int i = 0; i < sources; i++) {
                EvidenceRows.check(stop);
                sourceIndex = i;
                outputs.clear();
                progress("Analyzing and carving");
                InputSnapshot source;
                try {
                    source = engine.open(false, i);
                } catch (Exception failure) {
                    problem("source", failure);
                    for (int j = 0; j < examples; j++) {
                        refIndex = j;
                        record("pair", new JSONObject().put("status", "damaged-source-unavailable"));
                        unavailable++;
                    }
                    refIndex = -1;
                    continue;
                }
                try (InputSnapshot input = source) {
                    JSONObject row = analyze(false, i, input);
                    record("source", row);
                    int before = files;
                    process(input, row);
                    record("source-finished", new JSONObject().put("newFiles", files - before));
                }
            }
            EvidenceRows.check(stop);
            return finish("finished");
        } catch (Exception failure) {
            if (failure instanceof JournalFailure) throw failure;
            if (stop.getAsBoolean()) return finish("cancelled");
            record("batch-error", new JSONObject().put("error", failure.toString()));
            throw failure;
        } finally {
            for (Reference reference : references) reference.close();
        }
    }

    private JSONObject finish(String status) throws Exception {
        sourceIndex = refIndex = -1;
        JSONObject summary = new JSONObject().put("status", status).put("checkedPairs", pairs)
                .put("unavailablePairs", unavailable).put("plannedPairs", plannedPairs)
                .put("files", files).put("duplicates", duplicates).put("errors", errors)
                .put("unsuccessfulAttempts", rejected).put("bytes", outputBytes);
        record("summary", summary);
        return summary;
    }

    private JSONObject analyze(boolean ref, int index, InputSnapshot input) throws Exception {
        try {
            return engine.analyze(ref, index, input);
        } catch (Exception failure) {
            problem("analysis", failure);
            return new JSONObject().put("sha256", input.sha256).put("size", input.size);
        }
    }

    private void reference(int index) throws Exception {
        JSONObject row = new JSONObject();
        Reference reference = new Reference(index, null);
        try (InputSnapshot input = engine.open(true, index)) {
            row = analyze(true, index, input);
            JSONObject structure = row.optJSONObject("structure");
            JSONObject config = structure == null ? null : structure.optJSONObject("avcConfig");
            reference = new Reference(index, config);
            if (config != null && config.has("sha256")) {
                try {
                    FileRange range = new FileRange(input.size, config.getLong("offset"), config.getLong("length"));
                    if (range.length > 65536 || !RangeAnalysis.inspect(input.file, range, stop).sha256
                            .equals(config.getString("sha256"))) throw new IOException("AVC configuration identity mismatch");
                    reference.avc = PreparedExport.range(scratch, "avcC", input.file, range, stop);
                } catch (Exception failure) {
                    problem("reference-avc", failure);
                }
            }
            long prefix = RecoveryFragmentTrials.initializationBytes(row);
            if (prefix > 0) {
                reference.init = PreparedExport.range(scratch, "initialization", input.file,
                        new FileRange(input.size, 0, prefix), stop);
            }
        } catch (Exception failure) {
            if (stop.getAsBoolean() || failure instanceof JournalFailure) reference.close();
            reference.unavailable = !row.has("sha256");
            problem("reference-input", failure);
            row.put("error", failure.toString());
        }
        references.add(reference);
        candidates.add(new ReferencePlan.Candidate(Integer.toString(index), RecoveryProbe.facts(row)));
        record("reference", row);
    }

    private void process(InputSnapshot input, JSONObject row) throws Exception {
        JSONObject structure = row.optJSONObject("structure");
        long init = RecoveryFragmentTrials.initializationBytes(row);
        List<JSONObject> fragments = new ArrayList<>();
        List<FileRange> payloads = new ArrayList<>();
        if (input.size > 0) {
            FileRange head = new FileRange(input.size, 0, Math.min(input.size, FileRange.MAX_OPERATION_BYTES));
            attempt("remux", head, () -> remux(input, head));
            attempt("aac", null, () -> elementary(input, true));
            attempt("annex-b", null, () -> elementary(input, false));
            windows(input.size, 0, input.size, FragmentCarve.MAX_BYTES, range -> {
                attempt("gallery", range, () -> record("gallery", engine.gallery(input, range,
                        (part, extension, origin) -> attempt("gallery-file", part,
                                () -> save(input.file, part, "carved", extension, origin)))));
                long from = range.offset, end = from + range.length;
                while (from < end) {
                    FileRange remaining = new FileRange(input.size, from, end - from);
                    JSONObject result = scan(Task.FRAGMENTS, input, remaining);
                    if (result == null) break;
                    JSONArray found = result.optJSONArray("pairs");
                    if (found != null && found.length() > 0) {
                        fragments.add(result);
                        if (init > 0) attempt("source-fragments", remaining,
                                () -> carve(input, input.file, init, result));
                    }
                    long next = result.optLong("stopOffset", end);
                    if (next <= from || next >= end) break;
                    from = next;
                }
            });
            JSONArray boxes = structure == null ? null : structure.optJSONArray("boxes");
            for (int i = 0; boxes != null && i < boxes.length(); i++) {
                JSONObject box = boxes.getJSONObject(i);
                if (!"mdat".equals(box.optString("type"))) continue;
                long start = box.getLong("offset") + box.getInt("headerSize");
                long length = box.getLong("availableSize") - box.getInt("headerSize");
                if (length <= 0) continue;
                FileRange payload = new FileRange(input.size, start, length);
                payloads.add(payload);
                if (!box.optBoolean("complete") || structure.optBoolean("mediaWithoutObservedMovieBox"))
                    windows(input.size, start, length, FileRange.MAX_OPERATION_BYTES, part ->
                            attempt("stored-mdat", part, () -> save(input.file, part, "mdat", "bin",
                                    new JSONObject().put("origin", "exact-stored-media-payload"))));
            }
            if (payloads.isEmpty()) payloads.add(new FileRange(input.size, 0, input.size));
        }
        boolean relocatable = structure != null && structure.optBoolean("relocatableFragments");
        for (ReferencePlan.Ranked ranked : ReferencePlan.rank(RecoveryProbe.facts(row), candidates)) {
            EvidenceRows.check(stop);
            Reference ref = references.get(Integer.parseInt(ranked.candidate.id));
            refIndex = ref.index;
            progress("Reference " + (refIndex + 1) + " · pair " + (pairs + unavailable + 1));
            int before = files, failures = errors, repeats = duplicates;
            record("pair", new JSONObject().put("score", ranked.score).put("reasons", new JSONArray(ranked.reasons))
                    .put("hasAvcConfiguration", ref.avc != null).put("hasInitialization", ref.init != null)
                    .put("relocatableSource", relocatable).put("fragmentWindows", fragments.size())
                    .put("payloads", payloads.size()));
            if (ref.init != null) {
                if (relocatable) attempt("fragment-trial", null, () -> prepend(input, ref.init));
                for (JSONObject part : fragments)
                    attempt("reference-fragments", null, () -> carve(input, ref.init.file, ref.init.size, part));
            }
            if (ref.avc != null) {
                for (FileRange payload : payloads)
                    windows(input.size, payload.offset, payload.length, AvcSampleRecovery.MAX_BYTES, range ->
                            attempt("contiguous-avc", range, () -> avc(input, ref, range, false)));
                if (ref.config.optInt("nalLengthBytes") == 4)
                    windows(input.size, 0, input.size, AvcSampleRecovery.MAX_BYTES, range ->
                            attempt("search-avc", range, () -> {
                                long from = range.offset, end = from + range.length;
                                while (from < end) {
                                    EvidenceRows.check(stop);
                                    long next = avc(input, ref, new FileRange(input.size, from, end - from), true);
                                    if (next <= from || next >= end) break;
                                    from = next;
                                }
                            }));
                else record("search-avc", new JSONObject().put("status", "requires-four-byte-lengths"));
            }
            String status = ref.unavailable ? "reference-unavailable"
                    : ref.avc == null && ref.init == null ? "no-supported-reference-data" : "checked";
            record("pair-finished", new JSONObject().put("status", status)
                    .put("newFiles", files - before).put("errors", errors - failures)
                    .put("duplicates", duplicates - repeats));
            if (ref.unavailable) unavailable++;
            else pairs++;
            refIndex = -1;
        }
    }

    private void elementary(InputSnapshot input, boolean audio) throws Exception {
        Task task = audio ? Task.ADTS : Task.ANNEX_B;
        windows(input.size, 0, input.size, FileRange.MAX_OPERATION_BYTES, range -> {
            long from = range.offset, end = from + range.length;
            while (from < end) {
                FileRange remaining = new FileRange(input.size, from, end - from);
                JSONObject result = scan(task, input, remaining);
                if (result == null) break;
                JSONArray runs = result.optJSONArray("runs");
                for (int i = 0; runs != null && i < runs.length(); i++) {
                    JSONObject run = runs.getJSONObject(i);
                    attempt(task.name(), remaining, () -> {
                        FileRange part = new FileRange(input.size, run.getLong("offset"), run.getLong("length"));
                        if (part.offset < remaining.offset || part.offset + part.length > end)
                            throw new IOException("Candidate escapes scan");
                        save(input.file, part, audio ? "adts" : "annex-b", audio ? "aac" : "h264", run);
                        if (part.length <= RecoveryDecodeEngine.MAX_INPUT_BYTES)
                            record("strict-decode", engine.process(audio ? Task.DECODE_AUDIO : Task.DECODE_VIDEO,
                                    input.file, part, null, null, 0));
                        else record("strict-decode", scope(part).put("status", "exceeds-decode-budget"));
                    });
                }
                long next = result.optLong("resumeOffset", result.optLong("stopOffset", end));
                if (next <= from || next >= end) break;
                from = next;
            }
        });
    }

    private JSONObject scan(Task task, InputSnapshot source, FileRange range) throws Exception {
        EvidenceRows.check(stop);
        try {
            JSONObject report = engine.process(task, source.file, range, null, null, 0);
            if (report.optBoolean("ok") && (report.getLong("offset") != range.offset
                    || report.getLong("length") != range.length))
                throw new IOException("Scan scope mismatch");
            record(task.name(), report);
            return report.optBoolean("ok") ? report : null;
        } catch (Exception failure) {
            problem(task.name(), failure);
            return null;
        }
    }

    private void remux(InputSnapshot input, FileRange range) throws Exception {
        File output = PreparedExport.create(scratch);
        try {
            JSONObject report = engine.process(Task.REMUX, input.file, range, null, output, 0);
            record("remux", report.put("unattemptedTailBytes", input.size - range.length));
            if (report.optBoolean("ok")) {
                if (range.offset != report.getLong("sourceOffset") || range.length != report.getLong("sourceBytes"))
                    throw new IOException("Remux returned a different source range");
                saveDerivative(output, report.getLong("outputBytes"), "remux", "mp4", scope(range));
            }
        } finally {
            output.delete();
        }
    }

    private long avc(InputSnapshot input, Reference ref, FileRange range, boolean search) throws Exception {
        File raw = PreparedExport.create(scratch);
        try {
            JSONObject report = engine.process(search ? Task.SEARCH : Task.CONTIGUOUS, input.file, range,
                    ref.avc.file, raw, 0);
            if (report.has("referenceConfigSha256")) {
                if (!ref.config.getString("sha256").equals(report.getString("referenceConfigSha256")))
                    throw new IOException("Reference AVC configuration changed");
                report.put("referenceConfigOffset", ref.config.getLong("offset"));
            }
            record(search ? "search-avc" : "contiguous-avc", report.put("requestedRange", scope(range)));
            long next = report.optLong("stopOffset", range.offset);
            if (!report.optBoolean("ok")) return next;
            RecoveryAvcExport.validate(report, range, raw, search);
            String kind = search ? "search" : "contiguous";
            saveDerivative(raw, report.getLong("outputBytes"), kind, "h264", scope(range));
            File video = PreparedExport.create(scratch);
            try {
                JSONObject decode = engine.process(Task.TIMED, raw, new FileRange(raw.length(), 0, raw.length()),
                        null, video, report.getInt("referencePrefixBytes"));
                record("timed-avc", decode.put("selectedRange", scope(range)).put("mode", kind));
                JSONObject timed = decode.optJSONObject("timedMp4");
                if (decode.optBoolean("ok") && timed != null && timed.optBoolean("ok")
                        && decode.getLong("packetBytes") == raw.length())
                    saveDerivative(video, timed.getLong("outputBytes"), kind + "-estimated", "mp4", scope(range));
            } finally {
                video.delete();
            }
            return next;
        } finally {
            raw.delete();
        }
    }

    private void prepend(InputSnapshot input, PreparedExport init) throws Exception {
        if (input.size > FileRange.MAX_OPERATION_BYTES - init.size)
            throw new IOException("Fragment trial exceeds 256 MiB");
        File output = PreparedExport.create(scratch);
        try {
            try (FileInputStream prefix = new FileInputStream(init.file);
                    FileInputStream source = new FileInputStream(input.file);
                    FileOutputStream sink = new FileOutputStream(output)) {
                FragmentLayout.writeTrial(prefix.getChannel(), init.size, init.size, source.getChannel(),
                        input.size, sink, stop);
            }
            saveDerivative(output, init.size + input.size, "initialized", "mp4",
                    new JSONObject().put("initializationBytes", init.size).put("decodeStatus", "unverified"));
        } finally {
            output.delete();
        }
    }

    private void carve(InputSnapshot input, File initialization, long prefix, JSONObject part) throws Exception {
        long remaining = FileRange.MAX_OPERATION_BYTES - prefix;
        JSONArray pairs = part.getJSONArray("pairs");
        for (int i = 0; i < pairs.length(); i++) {
            JSONObject pair = pairs.getJSONObject(i);
            long moof = pair.getLong("moofBytes"), mdat = pair.getLong("mdatBytes");
            if (moof < 8 || mdat < 8 || moof > remaining || mdat > remaining - moof)
                throw new IOException("Fragment derivative exceeds 256 MiB budget");
            remaining -= moof + mdat;
        }
        File output = PreparedExport.create(scratch);
        try {
            JSONArray map;
            try (FileOutputStream sink = new FileOutputStream(output)) {
                map = RecoveryCarveExport.writeMedia(input, initialization, prefix, part, sink, stop);
            }
            saveDerivative(output, output.length(), "fragments", "mp4", new JSONObject()
                    .put("initializationBytes", prefix).put("sourceMap", map).put("decodeStatus", "unverified"));
        } finally {
            output.delete();
        }
    }

    private void saveDerivative(File output, long bytes, String kind, String extension, JSONObject origin)
            throws Exception {
        if (bytes <= 0 || output.length() != bytes) throw new IOException("Derivative length mismatch");
        save(output, new FileRange(bytes, 0, bytes), kind, extension, origin);
    }

    private void save(File input, FileRange range, String kind, String extension, JSONObject origin) throws Exception {
        EvidenceRows.check(stop);
        if (range.length <= 0 || !extension.matches("[a-z0-9]{1,16}")) throw new IOException("Invalid export");
        String hash = RangeAnalysis.inspect(input, range, stop).sha256;
        String name = outputs.get(hash);
        boolean duplicate = name != null;
        if (!duplicate) {
            String candidate = (refIndex < 0 ? "" : "ref-" + (refIndex + 1) + "-") + kind + "-"
                    + (outputs.size() + 1) + "." + extension;
            name = destination.save(sourceIndex, candidate, input, range);
            outputs.put(hash, name);
            files++;
            outputBytes += range.length;
        } else duplicates++;
        record("file", new JSONObject().put("path", name).put("duplicate", duplicate).put("sha256", hash)
                .put("length", range.length).put("origin", origin).put("method", kind));
    }

    private void progress(String label) {
        destination.progress("File " + (sourceIndex + 1) + " of " + sourceCount + " · " + label,
                pairs + unavailable, plannedPairs);
    }

    private interface Action { void run() throws Exception; }
    private interface Window { void run(FileRange range) throws Exception; }

    private void windows(long size, long start, long length, long maximum, Window window) throws Exception {
        long end = start + length;
        while (start < end) {
            EvidenceRows.check(stop);
            FileRange range = new FileRange(size, start, Math.min(maximum, end - start));
            window.run(range);
            start += range.length;
        }
    }

    private void attempt(String method, FileRange range, Action action) throws Exception {
        EvidenceRows.check(stop);
        try {
            action.run();
        } catch (Exception failure) {
            if (failure instanceof JournalFailure) throw failure;
            EvidenceRows.check(stop);
            errors++;
            record("error", scope(range).put("method", method).put("error", failure.toString()));
        }
    }

    private void problem(String method, Exception failure) throws Exception {
        if (failure instanceof JournalFailure) throw failure;
        EvidenceRows.check(stop);
        errors++;
        record("error", new JSONObject().put("method", method).put("error", failure.toString()));
    }

    private static JSONObject scope(FileRange range) throws Exception {
        JSONObject result = new JSONObject();
        if (range != null) result.put("offset", range.offset).put("length", range.length);
        return result;
    }

    private void record(String event, JSONObject details) throws JournalFailure {
        try {
            if (details.has("ok") && !details.optBoolean("ok")) rejected++;
            JSONObject row = new JSONObject().put("event", event).put("details", details);
            if (sourceIndex >= 0) row.put("source", sourceIndex + 1);
            if (refIndex >= 0) row.put("reference", refIndex + 1);
            destination.record(row);
        } catch (Exception failure) {
            throw new JournalFailure(failure);
        }
    }
}
