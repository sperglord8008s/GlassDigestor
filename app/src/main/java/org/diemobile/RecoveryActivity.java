// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;

import org.diemobile.recovery.ReferencePlan;
import static org.diemobile.RecoveryProbe.facts;
import org.diemobile.recovery.AdtsScan;
import org.diemobile.recovery.AvcSampleRecovery;
import org.diemobile.recovery.FragmentCarve;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class RecoveryActivity extends Activity {
    private static final int SOURCE = 1, REFERENCES = 2, EXPORT = 3, BATCH_FOLDER = 4;
    private static final int MAX_REFERENCES = RecoveryBatch.MAX_FILES;
    private static final int MAX_SOURCES = RecoveryBatch.MAX_FILES;
    private static final int MAX_SCAN_PASSES = 8;
    private static final int PROJECT_BOX_BUDGET = 131072;
    private static final long SNAPSHOT_BUDGET = 8L * 1024 * 1024 * 1024;
    private static final Object CHECKPOINT_LOCK = new Object();
    private static long checkpointRevision;
    private final ExecutorService tasks = Executors.newSingleThreadExecutor();
    private volatile boolean stopped;
    private LinearLayout pane;
    private final ArrayList<Uri> sources = new ArrayList<>();
    private final ArrayList<Uri> refs = new ArrayList<>();
    private File directory, checkpointFile, fragmentStorage;
    private boolean hasCheckpoint;
    private long activeCheckpointRevision;
    private JSONObject report;
    private List<Uri> capturedSources = Collections.emptyList();
    private List<Uri> capturedReferences = Collections.emptyList();
    private final ArrayList<InputSnapshot> owned = new ArrayList<>();
    private PreparedExport export;
    private boolean busy;
    private AtomicBoolean pauseScan;
    private int boxLimit = RecoveryProbe.DEFAULT_BOX_LIMIT;
    private int selectedSource;
    private int boxPage, avcPage, audioPage, avcScanIndex = -1, audioScanIndex = -1;
    private int fragmentScanIndex = -1;
    private int avcFpsOverride;
    private int minimumAudioFrames = AdtsScan.DEFAULT_MIN_FRAMES;
    private String status = "";
    private long offset, length;
    private final android.os.Handler batchUpdates = new android.os.Handler(android.os.Looper.getMainLooper());
    private android.widget.TextView batchLabel;
    private boolean awaitingBatch;
    private final Runnable refreshBatch = new Runnable() {
        @Override public void run() {
            if (isDestroyed() || isFinishing()) return;
            if (RecoveryBatchService.running) {
                awaitingBatch = false;
                if (batchLabel == null) render();
                if (batchLabel != null) batchLabel.setText(RecoveryBatchService.status);
            } else if (awaitingBatch && !RecoveryBatchService.status.isEmpty()) {
                awaitingBatch = false;
                render();
            } else if (!awaitingBatch && batchLabel != null) {
                render();
            }
            if (awaitingBatch || RecoveryBatchService.running) batchUpdates.postDelayed(this, 1000);
        }
    };

    @Override protected void onResume() {
        super.onResume();
        batchUpdates.removeCallbacks(refreshBatch);
        refreshBatch.run();
    }

    @Override protected void onPause() {
        batchUpdates.removeCallbacks(refreshBatch);
        super.onPause();
    }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        try {
            directory = java.nio.file.Files.createTempDirectory(
                    getCacheDir().toPath(), "glass-recover-").toFile();
        } catch (IOException failure) {
            finish();
            return;
        }
        checkpointFile = new File(getNoBackupFilesDir(), "glass-recover-checkpoint.json");
        fragmentStorage = new File(getNoBackupFilesDir(), "glass-recover-fragment-trials");
        hasCheckpoint = RecoveryCheckpoint.exists(checkpointFile);
        if (saved != null) {
            ArrayList<Uri> savedSources = saved.getParcelableArrayList("sources");
            ArrayList<Uri> savedRefs = saved.getParcelableArrayList("references");
            if (savedSources != null) sources.addAll(savedSources);
            if (savedRefs != null) refs.addAll(savedRefs);
            boxLimit = saved.getInt("boxLimit", RecoveryProbe.DEFAULT_BOX_LIMIT);
        }
        render();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putParcelableArrayList("sources", sources);
        out.putParcelableArrayList("references", refs);
        out.putInt("boxLimit", boxLimit);
    }

    private void render() {
        android.widget.ScrollView scroll = WorkbenchUi.scroll(this);
        pane = new LinearLayout(this);
        pane.setOrientation(LinearLayout.VERTICAL);
        int pad = WorkbenchUi.dp(this, 16);
        pane.setPadding(pad, pad, pad, pad);
        scroll.addView(pane);
        setContentView(scroll);
        pane.addView(WorkbenchUi.section(this, "Glass Recover"));
        batchLabel = null;
        if (RecoveryBatchService.running || awaitingBatch) {
            batchLabel = WorkbenchUi.prose(this, awaitingBatch ? "Starting automatic recovery…" : RecoveryBatchService.status);
            pane.addView(batchLabel);
            button("Cancel automatic recovery", RecoveryBatchService::cancel);
            note("Completed files stay in the chosen folder. You can leave this screen while the job runs.");
            return;
        }
        if (!RecoveryBatchService.status.isEmpty()) note(RecoveryBatchService.status);
        if (!status.isEmpty()) note(status);
        if (busy) {
            if (pauseScan != null && !pauseScan.get() && !stopped) {
                AtomicBoolean pause = pauseScan;
                button("Pause and save scan", () -> {
                    pause.set(true);
                    status = "Pausing scan…";
                    render();
                });
            }
            button("Cancel", () -> {
                stopped = true;
                status = "Cancelling…";
                render();
            });
            return;
        }
        if (hasCheckpoint && report == null)
            button("Resume last analysis", this::restoreAnalysis);
        if (hasCheckpoint) button("Clear saved analysis", this::clearSavedAnalysis);
        note("Add up to 64 damaged files and 64 working examples. Additional selections keep earlier files.");
        button("Add damaged files (" + sources.size() + ")", () -> pick(SOURCE));
        if (!sources.isEmpty()) button("Clear damaged files", () -> { sources.clear(); render(); });
        button("Add working references (" + refs.size() + ")", () -> pick(REFERENCES));
        if (!refs.isEmpty()) button("Clear references", () -> { refs.clear(); render(); });
        EditText limit = number("Maximum top-level boxes", boxLimit);
        note("Interactive analysis shares 131,072 box rows across the project. Automatic recovery applies the selected limit to each file separately.");
        button("Reset box limit", () -> limit.setText(Integer.toString(RecoveryProbe.DEFAULT_BOX_LIMIT)));
        if (!sources.isEmpty()) {
            pane.addView(WorkbenchUi.section(this, "Automatic recovery"));
            note(sources.size() + " damaged × " + refs.size() + " working = " + (sources.size() * refs.size())
                    + " pairings. Every source also gets standalone repair, audio, video and file carving. "
                    + "Choosing a folder starts the job. A new subfolder holds the recovered files and manifest. "
                    + "Large runs may take hours and use substantial storage. Each input can be up to 8 GiB.");
            button("Choose export folder and recover all", () -> {
                try {
                    int value = Integer.parseInt(limit.getText().toString());
                    if (value < 1 || value > RecoveryProbe.MAX_BOX_LIMIT) throw new NumberFormatException();
                    boxLimit = value;
                    startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION),
                            BATCH_FOLDER);
                } catch (NumberFormatException error) {
                    limit.setError("Enter a box limit from 1 to " + RecoveryProbe.MAX_BOX_LIMIT);
                }
            });
            pane.addView(WorkbenchUi.section(this, "Interactive analysis"));
        }
        if (!sources.isEmpty()) button("Analyze sources and references", () -> {
            try {
                int value = Integer.parseInt(limit.getText().toString());
                if (value < 1 || value > RecoveryProbe.MAX_BOX_LIMIT)
                    throw new IllegalArgumentException("Enter a box limit from 1 to " + RecoveryProbe.MAX_BOX_LIMIT);
                boxLimit = value;
                analyze();
            } catch (IllegalArgumentException error) {
                limit.setError(error.getMessage());
            }
        });
        if (report == null) return;
        try {
            JSONArray damaged = report.getJSONArray("damaged");
            pane.addView(WorkbenchUi.section(this, "Analysis"));
            for (int i = 0; i < damaged.length(); i++) {
                int index = i;
                JSONObject row = damaged.getJSONObject(i);
                button(row.getString("name"), () -> {
                    selectedSource = index;
                    boxPage = audioPage = avcPage = 0;
                    audioScanIndex = avcScanIndex = -1;
                    fragmentScanIndex = -1;
                    offset = 0;
                    length = owned.get(index) == null ? 0 : Math.min(owned.get(index).size, FileRange.MAX_OPERATION_BYTES);
                    render();
                });
            }
            JSONObject row = damaged.getJSONObject(selectedSource);
            note(row.getString("name") + "\nSHA-256 " + row.optString("sha256", "unavailable"));
            if (row.has("error")) note(row.getString("error"));
            if (row.has("metadataStatus")) note(row.getString("metadataStatus"));
            ReferencePlan.Facts observed = facts(row);
            if (observed.codec != null) note("Video codec " + observed.codec);
            if (observed.width != null && observed.height != null)
                note("Video size " + observed.width + " × " + observed.height + " px");
            if (observed.audioCodec != null) note("Audio codec " + observed.audioCodec);
            JSONObject scan = row.optJSONObject("structure");
            if (scan != null) showBoxes(scan);
            JSONArray ranking = row.optJSONArray("referenceOrder");
            if (ranking != null && ranking.length() > 0) {
                pane.addView(WorkbenchUi.section(this, "Reference order"));
                for (int i = 0; i < ranking.length(); i++) {
                    JSONObject candidate = ranking.getJSONObject(i);
                    JSONObject ref = report.getJSONArray("references")
                            .getJSONObject(candidate.getInt("referenceIndex"));
                    note(candidate.getString("name") + " · score " + candidate.getInt("score")
                            + "\n" + candidate.getJSONArray("reasons").join(", ")
                            + "\nSHA-256 " + ref.optString("sha256", "unavailable"));
                    if (ref.has("error")) note(ref.getString("error"));
                    if (ref.has("metadataStatus")) note(ref.getString("metadataStatus"));
                }
            }
            InputSnapshot input = owned.get(selectedSource);
            if (input != null) {
                pane.addView(WorkbenchUi.section(this, "Recover source bytes"));
                if (input.size <= PhotoRecReport.MAX_INPUT_BYTES)
                    button("Find embedded files in Gallerize", () -> startActivity(
                        new Intent(this, GallerizeActivity.class)
                                .putExtra("path", input.file.getAbsolutePath())
                                .putExtra("name", row.optString("name"))
                                .putExtra("sha256", input.sha256).putExtra("sourceSize", input.size)));
                else note("This source exceeds the existing Gallerize input limit of "
                        + PhotoRecReport.MAX_INPUT_BYTES + " bytes. Select a range to extract or scan here.");
                if (scan != null && scan.optBoolean("relocatableFragments")) {
                    showFragmentTrials(input, row, ranking);
                }
                note("Inspect carved files, hexadecimal bytes and entropy in Gallerize. Export a range here to preserve exact bytes, including incomplete media payloads.");
                EditText start = number("Physical offset in bytes", offset);
                button("Reset offset", () -> start.setText("0"));
                EditText count = number("Length in bytes", length);
                button("Reset length", () -> count.setText(Long.toString(Math.min(input.size, FileRange.MAX_OPERATION_BYTES))));
                button("Export exact range", () -> {
                    try {
                        offset = Long.parseLong(start.getText().toString());
                        length = Long.parseLong(count.getText().toString());
                        FileRange range = new FileRange(input.size, offset, length);
                        range.requireOperationBudget();
                        prepare(() -> PreparedExport.range(directory,
                                "source-" + (selectedSource + 1) + "-" + range.offset + "-"
                                        + range.length + ".bin",
                                input.file, range, () -> stopped));
                    } catch (Exception error) {
                        count.setError(error.getMessage());
                    }
                });
                showFragmentCarving(row, input, start, count, ranking);
                showMp4Rebuild(row, input, start, count);
                showAvcPayloadRecovery(row, input, start, count);
                showAudioRuns(row, input);
                EditText minimum = number("Minimum adjacent ADTS frames", minimumAudioFrames);
                button("Reset minimum ADTS frames", () ->
                        minimum.setText(Integer.toString(AdtsScan.DEFAULT_MIN_FRAMES)));
                note("AAC/ADTS scanning searches the selected byte range across gaps, up to 256 MiB per pass. Adjacent matching headers support each candidate. Decoding and CRC verification are separate checks.");
                JSONArray audioHistory = row.optJSONArray("adtsScans");
                if (audioHistory == null || audioHistory.length() < MAX_SCAN_PASSES) button("Scan range for AAC/ADTS", () -> {
                    try {
                        FileRange range = new FileRange(input.size,
                                Long.parseLong(start.getText().toString()),
                                Long.parseLong(count.getText().toString()));
                        range.requireOperationBudget();
                        int frames = Integer.parseInt(minimum.getText().toString());
                        if (frames < 2 || frames > AdtsScan.MAX_MIN_FRAMES)
                            throw new IllegalArgumentException("Enter 2–" + AdtsScan.MAX_MIN_FRAMES + " frames");
                        minimumAudioFrames = frames;
                        scanAudio(input, range, frames, row, 0);
                    } catch (Exception error) {
                        minimum.setError(error.getMessage());
                    }
                });
                else note("Eight AAC/ADTS scans are retained for this analysis. Export the report before starting a fresh analysis.");
                showAvcRuns(row, input);
                JSONArray avcHistory = row.optJSONArray("avcScans");
                if (avcHistory == null || avcHistory.length() < MAX_SCAN_PASSES) {
                    note("AVC/Annex B scanning looks for H.264 start codes, parameter sets and IDR slices within the selected byte range. A candidate ending at the range boundary may end inside a NAL unit.");
                    button("Scan range for H.264 Annex B", () -> {
                        try {
                            FileRange range = new FileRange(input.size,
                                    Long.parseLong(start.getText().toString()),
                                    Long.parseLong(count.getText().toString()));
                            range.requireOperationBudget();
                            scanAvc(input, range, row, 0);
                        } catch (Exception error) {
                            count.setError(error.getMessage());
                        }
                    });
                } else note("Eight H.264 scans are retained for this analysis. Export the report before starting a fresh analysis.");
            }
            button("Export analysis JSON", () -> prepare(() -> PreparedExport.stream(directory,
                    "glass-recover-analysis.json", "application/json",
                    writer -> EvidenceJson.write(writer, report, () -> stopped), () -> stopped)));
        } catch (Exception error) {
            note(error.toString());
        }
    }

    private void showAvcPayloadRecovery(JSONObject row, InputSnapshot input, EditText start, EditText count)
            throws Exception {
        pane.addView(WorkbenchUi.section(this, "Recover H.264 from MP4 payload"));
        note("Choose up to 64 MiB and a reference MP4 with the same H.264 settings. Use a known unit boundary for a contiguous run. Search across gaps to find video slices among audio or damaged bytes with four-byte NAL lengths. A gap may hide missing pictures or lead to a false match.");
        JSONArray history = row.optJSONArray("avcPayloadRecoveries");
        if (history != null && history.length() > 0) {
            JSONObject previous = history.getJSONObject(history.length() - 1);
            String result = previous.optString("stop", previous.optString("error"));
            JSONObject decode = previous.optJSONObject("strictDecode");
            if (decode != null) result += " · strict decode " + decode.optString("decodeStatus", "failed")
                    + " · " + decode.optInt("frames") + " video frames";
            if (previous.has("spans")) result += " · " + previous.getJSONArray("spans").length()
                    + " spans · " + previous.getLong("skippedBytes") + " bytes skipped · "
                    + previous.getLong("unsearchedBytes") + " bytes unsearched";
            JSONObject timed = decode == null ? null : decode.optJSONObject("timedMp4");
            if (timed != null && timed.optBoolean("ok"))
                result += " · estimated MP4 at " + timed.optInt("fpsNumerator") + "/"
                        + timed.optInt("fpsDenominator") + " fps";
            else if (timed != null) result += " · MP4 unavailable at " + timed.optString("failureStage")
                    + " · " + timed.optString("error");
            else if (decode != null && decode.has("error")) result += " · " + decode.optString("error");
            note("Last AVC payload recovery · " + result);
        }
        if (history != null && history.length() >= MAX_SCAN_PASSES) {
            note("Eight AVC payload recoveries are retained. Export the report before starting a fresh analysis.");
            return;
        }
        JSONArray references = report.getJSONArray("references");
        ArrayList<String> names = new ArrayList<>();
        ArrayList<Integer> indices = new ArrayList<>();
        for (int i = 0; i < references.length(); i++) {
            JSONObject reference = references.getJSONObject(i);
            if (!reference.has("sha256")) continue;
            names.add(reference.getString("name"));
            indices.add(i);
        }
        if (indices.isEmpty()) {
            note("Choose and analyze a reference MP4 to enable payload recovery.");
            return;
        }
        note("The ZIP keeps raw H.264 and source offsets. A complete strict decode with a known frame rate and picture order can also produce a silent MP4. Its constant timing is estimated. Missing time is closed up.");
        EditText rate = number("MP4 frame rate in fps · 0 uses H.264 timing, or enter 1–240", avcFpsOverride);
        button("Reset to H.264 timing", () -> {
            avcFpsOverride = 0;
            rate.setText("0");
        });
        for (boolean search : new boolean[]{false, true}) {
            button(search ? "Search for H.264 across gaps" : "Recover contiguous H.264", () -> {
                int fps;
                try {
                    fps = Integer.parseInt(rate.getText().toString());
                    if (fps < 0 || fps > RecoveryDecodeEngine.MAX_FPS) throw new NumberFormatException();
                } catch (NumberFormatException error) {
                    rate.setError("Enter 0 for automatic timing or a whole number from 1 to 240");
                    return;
                }
                try {
                    FileRange range = new FileRange(input.size, Long.parseLong(start.getText().toString()),
                            Long.parseLong(count.getText().toString()));
                    if (range.length <= 0 || range.length > AvcSampleRecovery.MAX_BYTES)
                        throw new IllegalArgumentException("Select a range of 1 byte to 64 MiB");
                    new AlertDialog.Builder(this).setTitle("Choose reference MP4")
                            .setItems(names.toArray(new String[0]), (dialog, which) -> recoverAvcPayload(
                                    row, input, range, indices.get(which), references.optJSONObject(indices.get(which)),
                                    search, fps)).show();
                } catch (IllegalArgumentException error) {
                    count.setError(error.getMessage());
                }
            });
        }
    }

    private void recoverAvcPayload(JSONObject row, InputSnapshot input, FileRange range, int index,
            JSONObject reference, boolean search, int fps) {
        avcFpsOverride = fps;
        offset = range.offset;
        length = range.length;
        start(search ? "Searching for H.264 across gaps…" : "Recovering length-prefixed H.264…", () -> {
            File scratch = PreparedExport.create(directory);
            File video = null;
            try {
                JSONObject result;
                try (InputSnapshot ref = acquireReference(index, reference.getLong("size"));
                        BinaryWorkerClient worker = new BinaryWorkerClient(this, RecoveryProbe.AVC_PAYLOAD_WORKER)) {
                    if (ref.size != reference.getLong("size") || !ref.sha256.equals(reference.getString("sha256")))
                        throw new IOException("Reference changed since analysis");
                    result = new JSONObject(worker.recoverAvcPayload(input.file, range, ref.file, scratch, search, () -> stopped));
                }
                result.put("sourceSha256", input.sha256).put("referenceSha256", reference.getString("sha256"))
                        .put("searchAcrossGaps", search).put("fpsOverride", fps)
                        .put("selectedOffset", range.offset).put("selectedLength", range.length);
                if (!result.optBoolean("ok")) {
                    String saved = recordScan(row, "avcPayloadRecoveries", result, 0);
                    return () -> {
                        status = result.optString("error", "No H.264 run anchored by a compatible IDR slice was recovered.");
                        showCheckpointStatus(saved);
                    };
                }
                RecoveryAvcExport.validate(result, range, scratch, search);
                try (BinaryWorkerClient decoder = new BinaryWorkerClient(this, RecoveryDecodeEngine.TIMED_AVC_WORKER)) {
                    video = PreparedExport.create(directory);
                    result.put("strictDecode", new JSONObject(decoder.timedAvc(scratch, video,
                            result.getInt("referencePrefixBytes"), fps, () -> stopped)));
                } catch (Exception unavailable) {
                    EvidenceRows.check(() -> stopped);
                    result.put("strictDecode", new JSONObject().put("decodeStatus", "unavailable")
                            .put("error", unavailable.toString()));
                }
                PreparedExport export = RecoveryAvcExport.prepare(directory, scratch, video, result, () -> stopped);
                String saved;
                try {
                    saved = recordScan(row, "avcPayloadRecoveries", result, 0);
                } catch (Exception failure) {
                    export.discard();
                    throw failure;
                }
                return () -> {
                    offerExport(export, result.optBoolean("includesEstimatedMp4")
                            ? "Raw H.264 and MP4 with estimated timing are ready."
                            : "Raw H.264 is ready. See the recovery report for MP4 details.");
                    if (!stopped && !isDestroyed()) showCheckpointStatus(saved);
                };
            } finally {
                scratch.delete();
                if (video != null) video.delete();
            }
        });
    }

    private void showMp4Rebuild(JSONObject row, InputSnapshot input, EditText start, EditText count)
            throws Exception {
        pane.addView(WorkbenchUi.section(this, "Rebuild MP4 container"));
        note("Copy intact H.264 or HEVC video and AAC audio packets into a fresh MP4. This requires readable track metadata and can save a prefix when later packets are damaged.");
        JSONArray history = row.optJSONArray("mp4Rebuilds");
        if (history != null && history.length() > 0) {
            JSONObject latest = history.getJSONObject(history.length() - 1);
            if (latest.optBoolean("ok")) {
                note("Last MP4 rebuild · " + latest.getString("remuxStatus") + " · "
                        + latest.getInt("videoPackets") + " video packets · " + latest.getLong("outputBytes") + " bytes");
            }
            String diagnostic = latest.optString("error");
            if (!diagnostic.isEmpty()) {
                String stage = latest.optString("failureStage").replace('-', ' ');
                note(stage.isEmpty() ? diagnostic : stage + " · " + diagnostic);
            }
        }
        if (history != null && history.length() >= MAX_SCAN_PASSES) {
            note("Eight MP4 rebuilds are retained. Export the report before starting a fresh analysis.");
            return;
        }
        button("Rebuild and save MP4 from range", () -> {
            try {
                FileRange range = new FileRange(input.size, Long.parseLong(start.getText().toString()),
                        Long.parseLong(count.getText().toString()));
                if (range.length == 0) throw new IllegalArgumentException("Select a nonempty range");
                range.requireOperationBudget();
                rebuildMp4(row, input, range);
            } catch (IllegalArgumentException | IOException error) {
                count.setError(error.getMessage());
            }
        });
    }

    private void rebuildMp4(JSONObject row, InputSnapshot input, FileRange range) {
        offset = range.offset;
        length = range.length;
        int sourceNumber = selectedSource + 1;
        start("Rebuilding MP4 container…", () -> {
            File file = PreparedExport.create(directory);
            boolean staged = false;
            try {
                JSONObject result;
                try (BinaryWorkerClient worker = new BinaryWorkerClient(this, RecoveryDecodeEngine.REMUX_WORKER)) {
                    result = new JSONObject(worker.remuxMp4(input.file, range, file, () -> stopped));
                }
                if (result.has("sourceOffset") && (result.getLong("sourceOffset") != range.offset
                        || result.getLong("sourceBytes") != range.length))
                    throw new IOException("MP4 rebuild report differs from the selected range");
                result.put("sourceSha256", input.sha256);
                if (!result.optBoolean("ok")) {
                    String saved = recordScan(row, "mp4Rebuilds", result, 0);
                    return () -> {
                        status = "MP4 rebuild could not finalize a video.";
                        showCheckpointStatus(saved);
                    };
                }
                boolean partial = result.getString("remuxStatus").equals("partial");
                long bytes = result.getLong("outputBytes");
                if (bytes <= 0) throw new IOException("MP4 worker returned an empty output");
                String name = "source-" + sourceNumber + "-" + range.offset
                        + (partial ? "-recovered-prefix.mp4" : "-rebuilt.mp4");
                PreparedExport prepared = PreparedExport.restore(directory, file.getPath(), name, "video/mp4", bytes);
                String saved = recordScan(row, "mp4Rebuilds", result, 0);
                staged = true;
                return () -> {
                    offerExport(prepared, partial ? "Recovered MP4 prefix ready." : "Rebuilt MP4 ready.");
                    if (!stopped && !isDestroyed()) showCheckpointStatus(saved);
                };
            } finally {
                if (!staged) file.delete();
            }
        });
    }

    private void showFragmentCarving(JSONObject row, InputSnapshot input, EditText start, EditText count,
            JSONArray ranking) throws Exception {
        pane.addView(WorkbenchUi.section(this, "Salvage fragmented MP4"));
        note("Search across damaged box boundaries in a selected range up to 64 MiB. Export packs the fragments whose sample spans fit in the surviving bytes.");
        JSONArray history = row.optJSONArray("fragmentCarves");
        if (history == null || history.length() < MAX_SCAN_PASSES) {
            button("Set length to carve limit", () -> {
                try {
                    long begin = Long.parseLong(start.getText().toString());
                    if (begin < 0 || begin >= input.size) throw new IllegalArgumentException("Offset is outside the source");
                    count.setText(Long.toString(Math.min(FragmentCarve.MAX_BYTES, input.size - begin)));
                } catch (IllegalArgumentException error) {
                    start.setError(error.getMessage());
                }
            });
            button("Carve MP4 fragments in range", () -> {
                try {
                    long begin = Long.parseLong(start.getText().toString());
                    FileRange range = new FileRange(input.size, begin, Long.parseLong(count.getText().toString()));
                    if (range.length <= 0 || range.length > FragmentCarve.MAX_BYTES)
                        throw new IllegalArgumentException("Select a range of 1 byte to 64 MiB");
                    carveFragments(input, range, row);
                } catch (IllegalArgumentException error) {
                    count.setError(error.getMessage());
                }
            });
        } else note("Eight fragment scans are retained. Export the report before starting a fresh analysis.");

        if (history == null || history.length() == 0) return;
        int selected = fragmentScanIndex < 0 ? history.length() - 1 : fragmentScanIndex;
        JSONObject carve = history.getJSONObject(selected);
        note("Fragment scan " + (selected + 1) + " of " + history.length());
        if (selected > 0) button("Previous fragment scan", () -> { fragmentScanIndex = selected - 1; render(); });
        if (selected + 1 < history.length())
            button("Next fragment scan", () -> { fragmentScanIndex = selected + 1; render(); });
        JSONArray pairs = carve.optJSONArray("pairs");
        if (pairs == null) {
            note(carve.optString("error", "Fragment results unavailable."));
            return;
        }
        note(pairs.length() + " supported fragment pairs · " + carve.getInt("rejectedAnchors")
                + " rejected anchors · " + carve.getString("stop") + " at byte " + carve.getLong("stopOffset"));
        if (pairs.length() == 0) return;
        note("The export keeps source order and stored timing. It can shorten an incomplete media-data box when all of its referenced samples survive. The ZIP includes the MP4 and its byte ranges.");
        long sourcePrefix = RecoveryFragmentTrials.initializationBytes(row);
        if (sourcePrefix > 0) button("Export salvaged MP4 with source initialization", () -> prepare(() ->
                RecoveryCarveExport.prepare(directory, input, input, sourcePrefix, carve, () -> stopped)));
        JSONArray references = report.getJSONArray("references");
        boolean hasReference = false;
        for (int i = 0; ranking != null && i < ranking.length(); i++) {
            int index = ranking.getJSONObject(i).getInt("referenceIndex");
            JSONObject reference = references.getJSONObject(index);
            long prefix = RecoveryFragmentTrials.initializationBytes(reference);
            if (prefix <= 0) continue;
            hasReference = true;
            button("Export salvage using " + reference.getString("name"), () -> prepare(() -> {
                try (InputSnapshot captured = acquireReference(index, reference.getLong("size"))) {
                    if (captured.size != reference.getLong("size") || !captured.sha256.equals(reference.getString("sha256")))
                        throw new IOException("Reference changed since analysis");
                    return RecoveryCarveExport.prepare(directory, input, captured, prefix, carve, () -> stopped);
                }
            }));
        }
        if (sourcePrefix == 0 && !hasReference)
            note("Add a reference with a compatible fragmented MP4 initialization and analyze again to export the video.");
    }

    private void carveFragments(InputSnapshot input, FileRange range, JSONObject row) {
        offset = range.offset;
        length = range.length;
        start("Carving fragmented MP4…", () -> {
            JSONObject result;
            try (BinaryWorkerClient worker = new BinaryWorkerClient(this, RecoveryProbe.CARVE_WORKER)) {
                result = new JSONObject(worker.carveFragments(input.file, range, () -> stopped));
            }
            if (result.optBoolean("ok") && (result.getLong("offset") != range.offset
                    || result.getLong("length") != range.length || result.getLong("fileSize") != input.size))
                throw new IOException("Fragment carve report differs from the selected range");
            String saved = recordScan(row, "fragmentCarves", result, 0);
            return () -> {
                fragmentScanIndex = -1;
                status = result.optBoolean("ok") ? "Fragment scan captured."
                        : result.optString("error", "Fragment carving failed.");
                showCheckpointStatus(saved);
            };
        });
    }

    private void scanAvc(InputSnapshot input, FileRange range, JSONObject row, int previousPass) {
        offset = range.offset;
        length = range.length;
        AtomicBoolean pause = new AtomicBoolean();
        start("Scanning range for H.264 Annex B…", () -> {
            JSONObject result;
            try (BinaryWorkerClient worker = new BinaryWorkerClient(this, "recovery-avc")) {
                result = new JSONObject(worker.scanAvc(input.file, range.offset, range.length,
                        () -> stopped, pause::get));
            }
            String saved = recordScan(row, "avcScans", result, previousPass);
            return () -> {
                avcPage = 0;
                avcScanIndex = -1;
                status = result.optBoolean("ok") ? "H.264 Annex B scan captured."
                        : result.optString("error", "H.264 Annex B scan failed.");
                showCheckpointStatus(saved);
            };
        }, pause);
    }

    private void showAvcRuns(JSONObject row, InputSnapshot input) throws Exception {
        JSONArray history = row.optJSONArray("avcScans");
        if (history == null || history.length() == 0) return;
        int selected = avcScanIndex < 0 ? history.length() - 1 : avcScanIndex;
        JSONObject scan = history.getJSONObject(selected);
        note("H.264 Annex B scan " + (selected + 1) + " of " + history.length());
        if (scan.has("continuedFromPass")) note("Continued from scan " + scan.getInt("continuedFromPass"));
        if (selected > 0) button("Previous H.264 scan", () -> {
            avcScanIndex = selected - 1;
            avcPage = 0;
            render();
        });
        if (selected + 1 < history.length()) button("Next H.264 scan", () -> {
            avcScanIndex = selected + 1;
            avcPage = 0;
            render();
        });
        JSONArray runs = scan.optJSONArray("runs");
        if (runs == null) {
            note(scan.optString("error", "This scan returned no ranges."));
            return;
        }
        note(runs.length() + " H.264 candidates · " + scan.optString("stop")
                + " at byte " + scan.optLong("stopOffset"));
        FileRange next = RecoveryCheckpoint.continuation(input.size, scan);
        if (next != null && history.length() < MAX_SCAN_PASSES) {
            button("Continue H.264 scan from byte " + next.offset,
                    () -> scanAvc(input, next, row, selected + 1));
        }
        int first = avcPage * 12;
        for (int i = first; i < Math.min(first + 12, runs.length()); i++) {
            JSONObject run = runs.getJSONObject(i);
            long start = run.getLong("offset"), bytes = run.getLong("length");
            button("Export H.264 bytes at " + start + " · " + run.getLong("idrUnits") + " IDR slices"
                            + (run.optBoolean("endsAtScanBoundary") ? " · uncertain end" : ""),
                    () -> prepare(() -> PreparedExport.range(directory, "source-" + (selectedSource + 1)
                                    + "-avc-" + start + "-" + bytes + ".h264",
                            input.file, new FileRange(input.size, start, bytes), () -> stopped)));
            showCandidateDecode(input, run, start, bytes, false);
        }
        if (avcPage > 0) button("Previous H.264 candidates", () -> { avcPage--; render(); });
        if (first + 12 < runs.length()) button("Next H.264 candidates", () -> { avcPage++; render(); });
    }

    private String recordScan(JSONObject row, String key, JSONObject result, int previousPass) throws Exception {
        EvidenceRows.check(() -> stopped);
        if (previousPass > 0) result.put("continuedFromPass", previousPass);
        JSONArray history = row.optJSONArray(key);
        boolean newHistory = history == null;
        if (newHistory) history = new JSONArray();
        history.put(result);
        row.put(key, history);
        try {
            writeActiveCheckpoint();
            return null;
        } catch (java.io.InterruptedIOException cancelled) {
            history.remove(history.length() - 1);
            if (newHistory) row.remove(key);
            throw cancelled;
        } catch (Exception failure) {
            return failure.toString();
        }
    }

    private void scanAudio(InputSnapshot input, FileRange range, int frames, JSONObject row,
            int previousPass) {
        offset = range.offset;
        length = range.length;
        AtomicBoolean pause = new AtomicBoolean();
        start("Scanning range for AAC/ADTS…", () -> {
            JSONObject result;
            try (BinaryWorkerClient worker = new BinaryWorkerClient(this, "recovery-adts")) {
                result = new JSONObject(worker.scanAdts(input.file, range.offset, range.length,
                        frames, () -> stopped, pause::get));
            }
            String saved = recordScan(row, "adtsScans", result, previousPass);
            return () -> {
                audioPage = 0;
                audioScanIndex = -1;
                status = result.optBoolean("ok") ? "AAC/ADTS scan captured."
                        : result.optString("error", "AAC/ADTS scan failed.");
                showCheckpointStatus(saved);
            };
        }, pause);
    }

    private void showAudioRuns(JSONObject row, InputSnapshot input) throws Exception {
        JSONArray history = row.optJSONArray("adtsScans");
        if (history == null || history.length() == 0) return;
        int selected = audioScanIndex < 0 ? history.length() - 1 : audioScanIndex;
        JSONObject scan = history.getJSONObject(selected);
        note("AAC/ADTS scan " + (selected + 1) + " of " + history.length());
        if (scan.has("continuedFromPass")) note("Continued from scan " + scan.getInt("continuedFromPass"));
        if (selected > 0) button("Previous audio scan", () -> {
            audioScanIndex = selected - 1;
            audioPage = 0;
            render();
        });
        if (selected + 1 < history.length()) button("Next audio scan", () -> {
            audioScanIndex = selected + 1;
            audioPage = 0;
            render();
        });
        JSONArray runs = scan.optJSONArray("runs");
        if (runs == null) {
            note(scan.optString("error", "This scan returned no ranges."));
            return;
        }
        note(runs.length() + " audio candidates · " + scan.optString("stop")
                + " at byte " + scan.optLong("stopOffset"));
        FileRange next = RecoveryCheckpoint.continuation(input.size, scan);
        if (next != null && history.length() < MAX_SCAN_PASSES) {
            button("Continue AAC/ADTS scan from byte " + next.offset, () -> {
                minimumAudioFrames = scan.optInt("minFrames", AdtsScan.DEFAULT_MIN_FRAMES);
                scanAudio(input, next, minimumAudioFrames, row, selected + 1);
            });
        }
        int first = audioPage * 12;
        for (int i = first; i < Math.min(first + 12, runs.length()); i++) {
            JSONObject run = runs.getJSONObject(i);
            long start = run.getLong("offset"), bytes = run.getLong("length");
            button("Select " + run.getLong("frames") + " ADTS frames at " + start
                    + " · " + run.getInt("sampleRateHz") + " Hz"
                    + (run.optBoolean("endsAtInterruption") ? " · partial run" : ""), () -> {
                offset = start;
                length = bytes;
                render();
            });
            button("Export AAC bytes at " + start, () -> prepare(() ->
                    PreparedExport.range(directory, "source-" + (selectedSource + 1)
                                    + "-adts-" + start + "-" + bytes + ".aac",
                            input.file, new FileRange(input.size, start, bytes), () -> stopped)));
            showCandidateDecode(input, run, start, bytes, true);
        }
        if (audioPage > 0) button("Previous audio candidates", () -> { audioPage--; render(); });
        if (first + 12 < runs.length()) button("Next audio candidates", () -> { audioPage++; render(); });
    }

    private void showCandidateDecode(InputSnapshot input, JSONObject run, long start, long bytes,
            boolean audio) {
        if (bytes > RecoveryDecodeEngine.MAX_INPUT_BYTES) {
            note("This candidate exceeds the 64 MiB strict decode limit.");
            return;
        }
        JSONObject result = run.optJSONObject("strictDecode");
        if (result != null) {
            if (result.has("frames")) {
                long frames = result.optLong("frames");
                String decoded = audio ? result.optLong("audioSamplesPerChannel")
                        + " samples per channel in " + frames + " frames" : frames + " video frames";
                note("Strict decode " + result.optString("decodeStatus") + " · " + decoded);
                if (result.optBoolean("layoutChanged")) note("The decoded stream layout changed within this range.");
            }
            if (!result.optBoolean("ok")) {
                String stage = result.optString("failureStage").replace('-', ' ');
                note(stage.isEmpty() ? result.optString("error") : stage + " · " + result.optString("error"));
            }
        }
        button((result == null ? "Strictly decode bytes at " : "Run strict decode again at ") + start,
                () -> decodeCandidate(input, run, new FileRange(input.size, start, bytes), audio));
    }

    private void decodeCandidate(InputSnapshot input, JSONObject run, FileRange range, boolean audio) {
        start("Decoding selected " + (audio ? "AAC" : "H.264") + " bytes…", () -> {
            JSONObject result;
            try (BinaryWorkerClient worker = new BinaryWorkerClient(this, RecoveryDecodeEngine.WORKER)) {
                result = new JSONObject(worker.decodeRecovery(input.file, range, audio, () -> stopped));
            }
            if (result.has("frames") && (range.offset != result.getLong("sourceOffset")
                    || range.length != result.getLong("sourceBytes")
                    || !(audio ? "aac" : "h264").equals(result.getString("decoder"))))
                throw new IOException("Decode report differs from the selected range or codec");
            EvidenceRows.check(() -> stopped);
            JSONObject previous = run.optJSONObject("strictDecode");
            run.put("strictDecode", result);
            String saved = null;
            try {
                writeActiveCheckpoint();
            } catch (java.io.InterruptedIOException cancelled) {
                if (previous == null) run.remove("strictDecode");
                else run.put("strictDecode", previous);
                throw cancelled;
            } catch (Exception failure) {
                saved = failure.toString();
            }
            String checkpointFailure = saved;
            return () -> {
                status = "Strict decode result captured.";
                showCheckpointStatus(checkpointFailure);
            };
        });
    }

    private void showFragmentTrials(InputSnapshot source, JSONObject sourceRow, JSONArray ranking)
            throws Exception {
        JSONArray references = report.getJSONArray("references");
        ArrayList<Integer> order = new ArrayList<>();
        boolean hasCandidate = false;
        note("These fragment pairs declare movie-fragment-relative offsets. A reference can supply initialization bytes. Track compatibility and timestamps remain hypotheses until decoded and compared.");
        for (int i = 0; i < ranking.length(); i++) {
            int index = ranking.getJSONObject(i).getInt("referenceIndex");
            order.add(index);
            JSONObject row = references.getJSONObject(index);
            if (RecoveryFragmentTrials.initializationBytes(row) == 0) continue;
            hasCandidate = true;
            button("Export fragment trial with " + row.getString("name"),
                    () -> prepare(() -> exportSingleTrial(source, references, index)));
        }
        JSONObject saved = sourceRow.optJSONObject("fragmentTrials");
        if (saved == null) {
            if (hasCandidate) button("Run and save ranked fragment trials", () ->
                    runFragmentTrials(source, sourceRow, references, order));
            return;
        }
        JSONArray outcomes = saved.getJSONArray("trialOrder");
        int planned = saved.getJSONArray("plannedReferenceIndices").length();
        note(outcomes.length() + " of " + planned + " fragment trials recorded.");
        for (int i = 0; i < outcomes.length(); i++) {
            JSONObject outcome = outcomes.getJSONObject(i);
            String name = references.getJSONObject(outcome.getInt("referenceIndex")).getString("name");
            note(name + " · " + outcome.getString("status").replace('-', ' '));
            if (outcome.has("error")) note(outcome.getString("error"));
        }
        if (outcomes.length() < planned) button("Continue saved fragment trials", () ->
                runFragmentTrials(source, sourceRow, references, order));
        if (outcomes.length() > 0) button("Export saved fragment trials", () ->
                prepare(() -> {
                    synchronized (CHECKPOINT_LOCK) {
                        return RecoveryFragmentTrials.export(directory, fragmentStorage, saved, source, () -> stopped);
                    }
                }));
    }

    private void runFragmentTrials(InputSnapshot source, JSONObject sourceRow, JSONArray references,
            List<Integer> order) {
        start("Running ranked fragment trials…", () -> {
            synchronized (CHECKPOINT_LOCK) {
                requireCurrentCheckpoint();
                JSONObject plan = sourceRow.optJSONObject("fragmentTrials");
                if (plan == null) {
                    plan = RecoveryFragmentTrials.plan(source, order);
                    sourceRow.put("fragmentTrials", plan);
                    try {
                        writeActiveCheckpoint();
                    } catch (Exception failure) {
                        sourceRow.remove("fragmentTrials");
                        throw failure;
                    }
                }
                RecoveryFragmentTrials.run(fragmentStorage, plan, source, references,
                        this::acquireReference, this::writeActiveCheckpoint, () -> stopped);
            }
            return () -> {
                hasCheckpoint = true;
                status = "Fragment trials recorded.";
            };
        });
    }

    private PreparedExport exportSingleTrial(InputSnapshot source, JSONArray references, int index)
            throws Exception {
        File storage = java.nio.file.Files.createTempDirectory(directory.toPath(), "fragment-trial-").toFile();
        try {
            JSONObject plan = RecoveryFragmentTrials.plan(source, Collections.singletonList(index));
            RecoveryFragmentTrials.run(storage, plan, source, references, this::acquireReference,
                    () -> {}, () -> stopped);
            return RecoveryFragmentTrials.export(directory, storage, plan, source, () -> stopped);
        } finally {
            RecoveryFragmentTrials.clear(storage);
        }
    }

    private InputSnapshot acquireReference(int index, long size) throws Exception {
        return acquire(capturedReferences.get(index), size);
    }

    private void writeActiveCheckpoint() throws Exception {
        synchronized (CHECKPOINT_LOCK) {
            requireCurrentCheckpoint();
            RecoveryCheckpoint.write(checkpointFile, report, capturedSources, capturedReferences, () -> stopped);
            activeCheckpointRevision = ++checkpointRevision;
        }
    }

    private void requireCurrentCheckpoint() throws IOException {
        EvidenceRows.check(() -> stopped);
        if (activeCheckpointRevision != checkpointRevision)
            throw new IOException("Saved analysis changed in another workbench. Reopen it to continue.");
    }

    private void clearSavedAnalysis() {
        start("Clearing saved analysis…", () -> {
            String cleanup;
            synchronized (CHECKPOINT_LOCK) {
                EvidenceRows.check(() -> stopped);
                if (report != null) requireCurrentCheckpoint();
                RecoveryCheckpoint.delete(checkpointFile);
                activeCheckpointRevision = ++checkpointRevision;
                cleanup = clearFragmentStorage();
                if (report != null) {
                    JSONArray damaged = report.getJSONArray("damaged");
                    for (int i = 0; i < damaged.length(); i++) damaged.getJSONObject(i).remove("fragmentTrials");
                }
            }
            return () -> {
                hasCheckpoint = false;
                status = cleanup == null ? "Saved analysis cleared." : cleanup;
            };
        });
    }

    private String clearFragmentStorage() {
        try {
            RecoveryFragmentTrials.clear(fragmentStorage);
            return null;
        } catch (IOException error) {
            return "Could not clear saved fragment initialization bytes. " + error.getMessage();
        }
    }

    private void showBoxes(JSONObject scan) throws Exception {
        if (!scan.getBoolean("ok")) {
            note(scan.optString("error"));
            return;
        }
        note(scan.getString("stop") + " at byte " + scan.getLong("stopOffset")
                + " of " + scan.getLong("fileSize"));
        note("These are top-level box-shaped ranges. Nested tables, packet boundaries and decodability need separate verification.");
        if (scan.has("boxLimit")) note("Effective box limit " + scan.getInt("boxLimit"));
        if (scan.optBoolean("mediaWithoutObservedMovieBox"))
            note("Media data is visible without a complete top-level movie box in the observed range.");
        JSONArray boxes = scan.getJSONArray("boxes");
        int first = boxPage * 32;
        for (int i = first; i < Math.min(first + 32, boxes.length()); i++) {
            JSONObject box = boxes.getJSONObject(i);
            long start = box.getLong("offset"), available = box.getLong("availableSize");
            note(box.getString("type") + " at " + start + " · " + available + " of "
                    + box.getLong("declaredSize") + " bytes");
            if (box.getString("type").equals("mdat")) {
                int header = box.getInt("headerSize");
                button("Select stored media payload at " + (start + header), () -> {
                    offset = start + header;
                    length = available - header;
                    render();
                });
            }
        }
        if (boxPage > 0) button("Previous boxes", () -> { boxPage--; render(); });
        if (first + 32 < boxes.length()) button("Next boxes", () -> { boxPage++; render(); });
    }

    private EditText number(String label, long value) {
        EditText view = new EditText(this);
        view.setInputType(InputType.TYPE_CLASS_NUMBER);
        view.setContentDescription(label);
        note(label);
        view.setText(Long.toString(value));
        pane.addView(view);
        return view;
    }

    private void note(String text) { pane.addView(WorkbenchUi.prose(this, text)); }

    private void button(String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setOnClickListener(view -> action.run());
        pane.addView(button);
    }

    private void pick(int request) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, request);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == BATCH_FOLDER) {
            if (result != RESULT_OK || data == null || data.getData() == null || sources.isEmpty()) return;
            Uri tree = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(tree,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (SecurityException ignored) {
                // Providers may offer only task-scoped access.
            }
            try {
                if (!RecoveryBatchService.running) {
                    RecoveryBatchService.status = "";
                    awaitingBatch = true;
                    startForegroundService(new Intent(this, RecoveryBatchService.class).setData(tree)
                            .putParcelableArrayListExtra("sources", new ArrayList<>(sources))
                            .putParcelableArrayListExtra("references", new ArrayList<>(refs))
                            .putExtra("boxLimit", boxLimit));
                    batchUpdates.removeCallbacks(refreshBatch);
                    batchUpdates.postDelayed(refreshBatch, 500);
                }
                status = "";
            } catch (RuntimeException failure) {
                awaitingBatch = false;
                status = "Automatic recovery could not start. " + failure;
            }
            render();
            return;
        }
        if (request == EXPORT) {
            PreparedExport staged = export;
            export = null;
            if (staged == null) return;
            if (result != RESULT_OK || data == null || data.getData() == null) {
                staged.discard();
                return;
            }
            Uri target = data.getData();
            if (sources.contains(target) || refs.contains(target) || capturedSources.contains(target)
                    || capturedReferences.contains(target)) {
                staged.discard();
                status = "Choose a new document for the export.";
                render();
                return;
            }
            start("Writing export…", () -> {
                try (OutputStream out = getContentResolver().openOutputStream(target, "wt")) {
                    if (out == null) throw new IOException("Export destination is unavailable");
                    staged.copyTo(out, () -> stopped);
                } finally {
                    staged.discard();
                }
                return () -> status = "Export written.";
            });
            return;
        }
        if ((request != SOURCE && request != REFERENCES) || result != RESULT_OK || data == null) return;
        ArrayList<Uri> selected = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null && !selected.contains(uri)) selected.add(uri);
            }
        } else if (data.getData() != null) selected.add(data.getData());
        int maximum = request == SOURCE ? MAX_SOURCES : MAX_REFERENCES;
        ArrayList<Uri> destination = request == SOURCE ? sources : refs;
        selected.removeAll(destination);
        if (destination.size() + selected.size() > maximum) {
            status = "Selection unchanged. Add up to " + (maximum - destination.size()) + " more files for this role.";
        } else if (!selected.isEmpty()) {
            for (Uri uri : selected) {
                try {
                    getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (SecurityException ignored) {
                    // The provider may grant only the active session.
                }
            }
            destination.addAll(selected);
            status = "Selection updated. Start automatic recovery or analyze to capture these inputs.";
        }
        render();
    }

    private void analyze() {
        List<Uri> damaged = new ArrayList<>(sources), references = new ArrayList<>(refs);
        int requestedLimit = boxLimit;
        int limit = Math.min(requestedLimit, PROJECT_BOX_BUDGET / (damaged.size() + references.size()));
        start("Capturing and analyzing selected files…", () -> {
            ArrayList<InputSnapshot> captured = new ArrayList<>();
            boolean published = false;
            try {
                JSONArray referenceRows = new JSONArray(), sourceRows = new JSONArray();
                ArrayList<ReferencePlan.Candidate> candidates = new ArrayList<>();
                long remaining = SNAPSHOT_BUDGET;
                for (Uri uri : references) {
                    try (InputSnapshot input = acquire(uri, remaining)) {
                        JSONObject row = RecoveryDocuments.analyzeInput(this, () -> stopped, uri, input, limit);
                        candidates.add(new ReferencePlan.Candidate(Integer.toString(referenceRows.length()), facts(row)));
                        referenceRows.put(row);
                    } catch (Exception error) {
                        EvidenceRows.check(() -> stopped);
                        candidates.add(new ReferencePlan.Candidate(Integer.toString(referenceRows.length()), facts(new JSONObject())));
                        referenceRows.put(new JSONObject().put("name", RecoveryDocuments.name(this, uri)).put("error", error.toString()));
                    }
                }
                for (Uri uri : damaged) {
                    InputSnapshot input = null;
                    JSONObject row;
                    try {
                        input = acquire(uri, remaining);
                        captured.add(input);
                        remaining -= input.size;
                        row = RecoveryDocuments.analyzeInput(this, () -> stopped, uri, input, limit);
                    } catch (Exception error) {
                        EvidenceRows.check(() -> stopped);
                        if (input == null) captured.add(null);
                        row = new JSONObject().put("name", RecoveryDocuments.name(this, uri)).put("error", error.toString());
                        if (input != null) row.put("sha256", input.sha256).put("size", input.size);
                    }
                    JSONArray order = new JSONArray();
                    for (ReferencePlan.Ranked candidate : ReferencePlan.rank(facts(row), candidates)) {
                        int index = Integer.parseInt(candidate.candidate.id);
                        order.put(new JSONObject().put("referenceIndex", index)
                                .put("name", referenceRows.getJSONObject(index).getString("name"))
                                .put("score", candidate.score).put("reasons", new JSONArray(candidate.reasons)));
                    }
                    row.put("referenceOrder", order);
                    sourceRows.put(row);
                }
                JSONObject completed = new JSONObject().put("schema", "org.diemobile.glass-recover")
                        .put("schemaVersion", 1).put("requestedBoxLimit", requestedLimit)
                        .put("effectiveBoxLimit", limit).put("projectBoxBudget", PROJECT_BOX_BUDGET)
                        .put("snapshotBudgetBytes", SNAPSHOT_BUDGET)
                        .put("damaged", sourceRows).put("references", referenceRows);
                EvidenceRows.check(() -> stopped);
                String saved, cleanup;
                synchronized (CHECKPOINT_LOCK) {
                    saved = saveCheckpoint(completed, damaged, references);
                    cleanup = saved == null ? clearFragmentStorage() : null;
                }
                published = true;
                return () -> {
                    if (stopped) {
                        closeAll(captured);
                        if (isDestroyed()) directory.delete();
                        return;
                    }
                    showAnalysis(completed, damaged, references, captured);
                    status = "Analysis captured.";
                    showCheckpointStatus(saved);
                    if (cleanup != null) status += " " + cleanup;
                };
            } finally {
                if (!published) closeAll(captured);
            }
        });
    }

    private String saveCheckpoint(JSONObject captured, List<Uri> damaged, List<Uri> references) {
        try {
            RecoveryCheckpoint.write(checkpointFile, captured, damaged, references, () -> stopped);
            activeCheckpointRevision = ++checkpointRevision;
            return null;
        } catch (Exception failure) {
            // An unsaved analysis cannot update a different analysis's durable trial storage.
            activeCheckpointRevision = RecoveryCheckpoint.exists(checkpointFile) ? -1 : checkpointRevision;
            return failure.toString();
        }
    }

    private void showCheckpointStatus(String failure) {
        hasCheckpoint = RecoveryCheckpoint.exists(checkpointFile);
        if (failure != null) status += " Checkpoint unavailable. " + failure;
    }

    private void showAnalysis(JSONObject completed, List<Uri> damaged, List<Uri> references,
            ArrayList<InputSnapshot> captured) {
        closeAll(owned);
        owned.clear();
        owned.addAll(captured);
        report = completed;
        capturedSources = damaged;
        capturedReferences = references;
        selectedSource = boxPage = audioPage = avcPage = 0;
        audioScanIndex = avcScanIndex = -1;
        fragmentScanIndex = -1;
        offset = 0;
        length = owned.get(0) == null ? 0 : Math.min(owned.get(0).size, FileRange.MAX_OPERATION_BYTES);
    }

    private void restoreAnalysis() {
        start("Reacquiring checkpoint sources and verifying SHA-256…", () -> {
            RecoveryCheckpoint checkpoint;
            long revision;
            synchronized (CHECKPOINT_LOCK) {
                checkpoint = RecoveryCheckpoint.read(checkpointFile, MAX_SOURCES, MAX_REFERENCES);
                revision = checkpointRevision;
            }
            JSONArray rows = checkpoint.report.getJSONArray("damaged");
            ArrayList<InputSnapshot> restored = new ArrayList<>();
            boolean published = false;
            try {
                long remaining = SNAPSHOT_BUDGET;
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.getJSONObject(i);
                    if (!row.has("sha256")) {
                        restored.add(null);
                        continue;
                    }
                    long size = row.getLong("size");
                    if (size < 0 || size > remaining)
                        throw new IOException("Recovered project exceeds the source snapshot budget");
                    InputSnapshot source = acquire(checkpoint.sources.get(i), size);
                    restored.add(source);
                    if (source.size != size || !source.sha256.equals(row.getString("sha256")))
                        throw new IOException("Source " + (i + 1) + " changed since analysis");
                    remaining -= source.size;
                }
                EvidenceRows.check(() -> stopped);
                synchronized (CHECKPOINT_LOCK) {
                    if (revision != checkpointRevision)
                        throw new IOException("Saved analysis changed while reading sources. Reopen it to continue.");
                    activeCheckpointRevision = revision;
                }
                published = true;
                return () -> {
                    if (stopped) {
                        closeAll(restored);
                        if (isDestroyed()) directory.delete();
                        return;
                    }
                    sources.clear();
                    sources.addAll(checkpoint.sources);
                    refs.clear();
                    refs.addAll(checkpoint.references);
                    boxLimit = checkpoint.report.optInt("requestedBoxLimit", RecoveryProbe.DEFAULT_BOX_LIMIT);
                    showAnalysis(checkpoint.report, checkpoint.sources, checkpoint.references, restored);
                    status = "Analysis restored and source identities verified.";
                };
            } finally {
                if (!published) closeAll(restored);
            }
        });
    }

    private InputSnapshot acquire(Uri uri, long maximum) throws Exception {
        return RecoveryDocuments.acquire(this, uri, directory, maximum, () -> stopped);
    }

    private interface Operation { Runnable run() throws Exception; }

    private void start(String label, Operation operation) {
        start(label, operation, null);
    }

    private void start(String label, Operation operation, AtomicBoolean pause) {
        busy = true;
        stopped = false;
        pauseScan = pause;
        status = label;
        render();
        tasks.execute(() -> {
            Runnable completion;
            try {
                completion = operation.run();
            } catch (Exception failure) {
                completion = () -> status = stopped ? "Cancelled." : failure.toString();
            }
            Runnable result = completion;
            runOnUiThread(() -> {
                busy = false;
                pauseScan = null;
                if (stopped) status = "Cancelled.";
                result.run();
                if (!isDestroyed()) render();
            });
        });
    }

    private interface ExportOperation { PreparedExport run() throws Exception; }

    private void prepare(ExportOperation operation) {
        start("Preparing export…", () -> {
            PreparedExport staged = operation.run();
            return () -> offerExport(staged, "Export ready.");
        });
    }

    private void offerExport(PreparedExport staged, String message) {
        if (stopped || isDestroyed()) {
            staged.discard();
            if (isDestroyed()) directory.delete();
            return;
        }
        export = staged;
        status = message;
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(staged.mime)
                .putExtra(Intent.EXTRA_TITLE, staged.name), EXPORT);
    }

    private static void closeAll(List<InputSnapshot> inputs) {
        for (InputSnapshot input : inputs) if (input != null) input.close();
    }

    @Override protected void onDestroy() {
        stopped = true;
        if (export != null) export.discard();
        tasks.execute(() -> {
            closeAll(owned);
            if (directory != null) directory.delete();
        });
        tasks.shutdown();
        super.onDestroy();
    }
}
