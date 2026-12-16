// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import android.content.Context;
import android.net.Uri;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Runs the same isolated actions as the manual workbench against private snapshots. */
final class RecoveryBatchEngine implements RecoveryBatch.Engine {
    private final Context context;
    private final List<Uri> sources, references;
    private final File scratch;
    private final BooleanSupplier stop;
    private final int limit;

    RecoveryBatchEngine(Context context, List<Uri> sources, List<Uri> references, File scratch,
            int limit, BooleanSupplier stop) {
        this.context = context;
        this.sources = sources;
        this.references = references;
        this.scratch = scratch;
        this.limit = limit;
        this.stop = stop;
    }

    @Override public InputSnapshot open(boolean reference, int index) throws Exception {
        Uri uri = (reference ? references : sources).get(index);
        try {
            return RecoveryDocuments.acquire(context, uri, scratch, RecoveryBatch.MAX_INPUT, stop);
        } catch (Exception failure) {
            throw new IOException(RecoveryDocuments.name(context, uri) + " · " + failure, failure);
        }
    }

    @Override public JSONObject analyze(boolean reference, int index, InputSnapshot input) throws Exception {
        return RecoveryDocuments.analyzeInput(context, stop, (reference ? references : sources).get(index),
                input, limit);
    }

    @Override public JSONObject process(RecoveryBatch.Task task, File input, FileRange range, File config,
            File output, int prefix) throws Exception {
        String engine;
        switch (task) {
            case REMUX: engine = RecoveryDecodeEngine.REMUX_WORKER; break;
            case FRAGMENTS: engine = RecoveryProbe.CARVE_WORKER; break;
            case ADTS: engine = "recovery-adts"; break;
            case ANNEX_B: engine = "recovery-avc"; break;
            case DECODE_AUDIO: case DECODE_VIDEO: engine = RecoveryDecodeEngine.WORKER; break;
            case TIMED: engine = RecoveryDecodeEngine.TIMED_AVC_WORKER; break;
            case SEARCH: case CONTIGUOUS: engine = RecoveryProbe.AVC_PAYLOAD_WORKER; break;
            default: throw new IOException("Unknown recovery action");
        }
        try (BinaryWorkerClient worker = new BinaryWorkerClient(context, engine)) {
            String report;
            switch (task) {
                case REMUX:
                    report = worker.remuxMp4(input, range, output, stop);
                    break;
                case FRAGMENTS:
                    report = worker.carveFragments(input, range, stop);
                    break;
                case ADTS:
                    report = worker.scanAdts(input, range.offset, range.length, 2, stop, null);
                    break;
                case ANNEX_B:
                    report = worker.scanAvc(input, range.offset, range.length, stop, null);
                    break;
                case DECODE_AUDIO: case DECODE_VIDEO:
                    report = worker.decodeRecovery(input, range, task == RecoveryBatch.Task.DECODE_AUDIO, stop);
                    break;
                case TIMED:
                    report = worker.timedAvc(input, output, prefix, 0, stop);
                    break;
                case SEARCH: case CONTIGUOUS:
                    report = worker.recoverAvcPayload(input, range, config, output,
                            task == RecoveryBatch.Task.SEARCH, true, stop);
                    break;
                default: throw new IOException("Unknown recovery action");
            }
            return new JSONObject(report);
        }
    }

    @Override public JSONObject gallery(InputSnapshot input, FileRange range, RecoveryBatch.Hit hit) throws Exception {
        // The gallery owns its input. Pass a bounded snapshot so both engines can inspect every window.
        PreparedExport part = null;
        try {
            File selected = input.file;
            if (range.offset != 0 || range.length != input.size) {
                part = PreparedExport.range(scratch, "gallery.bin", input.file, range, stop);
                selected = part.file;
            }
            try (GallerizeSession session = GallerizeSession.open(selected, scratch, "batch.bin",
                    part == null ? input.sha256 : null, range.length, null,
                    new BinaryWorkerClient(context, "photorec"), new BinaryWorkerClient(context, "binwalk"), stop)) {
                ContentMap map = session.digest(stop);
                int bounded = 0;
                for (ContentMap.Card card : map.cards) {
                    EvidenceRows.check(stop);
                    if (card.nativeRow < 0 || !RecoveredFiles.fileCard(card)) continue;
                    FileRange local = card.range(range.length);
                    FileRange absolute = new FileRange(input.size, range.offset + local.offset, local.length);
                    hit.found(absolute, RecoveredFiles.extension(card.format), new JSONObject()
                            .put("offset", absolute.offset).put("windowOffset", range.offset)
                            .put("findingInWindow", card.json()));
                    bounded++;
                }
                return new JSONObject().put("offset", range.offset).put("length", range.length)
                        .put("boundedNativeFiles", bounded).put("status", session.statusSummary());
            }
        } finally {
            if (part != null) part.discard();
        }
    }
}
