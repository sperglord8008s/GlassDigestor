// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import org.diemobile.recovery.IsoBmffScan;
import org.diemobile.recovery.ReferencePlan;
import org.diemobile.recovery.FragmentLayout;
import org.diemobile.recovery.FragmentCarve;
import org.diemobile.recovery.AdtsScan;
import org.diemobile.recovery.AnnexBScan;
import org.diemobile.recovery.AvcReference;
import org.diemobile.recovery.AvcSampleRecovery;
import org.diemobile.recovery.AvcSliceCarve;
import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.channels.FileChannel;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.function.BooleanSupplier;

/** JSON adapter for the descriptor-only structural scan. */
final class RecoveryProbe {
    static final int DEFAULT_BOX_LIMIT = 4096;
    static final int MAX_BOX_LIMIT = 65536;
    static final String CARVE_WORKER = "recovery-fragments";
    static final String AVC_PAYLOAD_WORKER = "recovery-avc-payload";

    static String scan(FileChannel input, int limit, BooleanSupplier cancelled) throws Exception {
        if (limit < 1 || limit > MAX_BOX_LIMIT)
            throw new IllegalArgumentException("Box limit must be between 1 and " + MAX_BOX_LIMIT);
        IsoBmffScan.Report result = IsoBmffScan.scan(input, limit, cancelled);
        JSONArray boxes = new JSONArray();
        for (IsoBmffScan.Box box : result.boxes) {
            boxes.put(new JSONObject().put("type", box.type).put("offset", box.offset)
                    .put("declaredSize", box.declaredSize).put("availableSize", box.availableSize)
                    .put("headerSize", box.headerSize).put("extendsToEof", box.extendsToEof)
                    .put("complete", box.complete()));
        }
        JSONObject avc = new JSONObject();
        if (result.containsComplete("moov")) {
            try {
                AvcReference config = AvcReference.read(input, cancelled);
                byte[] record = config.configurationRecord();
                avc.put("offset", config.offset).put("length", record.length).put("nalLengthBytes", config.lengthBytes)
                        .put("sha256", Inspector.toHex(MessageDigest.getInstance("SHA-256").digest(record)));
            } catch (java.io.IOException unsupported) {
                avc.put("error", unsupported.getMessage());
            }
        }
        return new JSONObject().put("ok", true).put("strategy", "iso-bmff-top-level").put("avcConfig", avc)
                .put("boxLimit", limit).put("fileSize", result.fileSize)
                .put("stopOffset", result.stopOffset).put("stop", result.stop.name())
                .put("mediaWithoutObservedMovieBox", result.mediaWithoutObservedMovieBox())
                .put("initializationBytes", FragmentLayout.initializationLength(input, result, cancelled))
                .put("relocatableFragments", FragmentLayout.isRelocatableSequence(input, result, cancelled))
                .put("boxes", boxes).toString();
    }

    private static JSONObject node(JSONObject row, String name) {
        JSONObject metadata = row.optJSONObject("metadata");
        JSONObject property = metadata == null ? null : metadata.optJSONObject(name);
        JSONObject value = property == null ? null : property.optJSONObject("node");
        return value == null ? new JSONObject() : value;
    }

    private static String codec(JSONObject row, String property) {
        Object value = node(row, property).opt("value");
        return value instanceof String && !((String) value).isEmpty() ? (String) value : null;
    }

    static ReferencePlan.Facts facts(JSONObject row) {
        int width = node(row, "width").optInt("value"), height = node(row, "height").optInt("value");
        JSONObject structure = row.optJSONObject("structure");
        JSONObject config = structure == null ? null : structure.optJSONObject("avcConfig");
        return new ReferencePlan.Facts(codec(row, "video-codec"),
                config != null && config.has("sha256") ? config.optString("sha256") : null, null, codec(row, "audio-codec"),
                width > 0 ? width : null, height > 0 ? height : null);
    }

    static String adts(FileChannel input, long offset, long length, int minimum,
            BooleanSupplier cancelled) throws Exception {
        AdtsScan.Report report = AdtsScan.scan(input, offset, length, minimum, cancelled);
        JSONArray runs = new JSONArray();
        for (AdtsScan.Run run : report.runs) {
            runs.put(new JSONObject().put("origin", "exact-source-byte-range")
                    .put("offset", run.offset).put("length", run.length).put("frames", run.frames)
                    .put("sampleRateHz", run.sampleRate).put("profile", run.profile)
                    .put("channelConfiguration", run.channelConfiguration).put("mpegId", run.mpegId)
                    .put("endsAtInterruption", run.endsAtInterruption)
                    .put("decodeStatus", "unverified"));
        }
        return new JSONObject().put("ok", true).put("strategy", "adjacent-aac-adts")
                .put("offset", offset).put("length", length).put("minFrames", minimum)
                .put("stopOffset", report.stopOffset).put("resumeOffset", report.resumeOffset)
                .put("stop", report.stop.name())
                .put("runLimit", AdtsScan.MAX_RUNS)
                .put("runs", runs).toString();
    }
    static String avc(FileChannel input, long offset, long length, BooleanSupplier cancelled)
            throws Exception {
        AnnexBScan.Report report = AnnexBScan.scanAvc(input, offset, length, cancelled);
        JSONArray runs = new JSONArray();
        for (AnnexBScan.Run run : report.runs) {
            runs.put(new JSONObject().put("origin", "exact-source-byte-range")
                    .put("offset", run.offset).put("length", run.length).put("idrUnits", run.idrUnits)
                    .put("endsAtScanBoundary", run.endsAtScanBoundary).put("decodeStatus", "unverified"));
        }
        return new JSONObject().put("ok", true).put("strategy", "avc-annex-b")
                .put("offset", offset).put("length", length).put("stopOffset", report.stopOffset)
                .put("stop", report.stop.name()).put("runs", runs).toString();
    }

    static String fragments(FileChannel input, long offset, long length, BooleanSupplier cancelled)
            throws Exception {
        FragmentCarve.Report report = FragmentCarve.scan(input, offset, length, cancelled);
        JSONArray pairs = new JSONArray();
        for (FragmentCarve.Pair pair : report.pairs) {
            pairs.put(new JSONObject().put("offset", pair.offset).put("moofBytes", pair.moofBytes)
                    .put("mdatBytes", pair.mdatBytes).put("observedMdatBytes", pair.observedMdatBytes)
                    .put("declaredMdatBytes", pair.declaredMdatBytes).put("mdatHeaderBytes", pair.mdatHeaderBytes)
                    .put("samples", pair.samples));
        }
        return new JSONObject().put("ok", true).put("strategy", "fmp4-fragment-carve")
                .put("offset", offset).put("length", length).put("fileSize", input.size())
                .put("stop", report.stop.name()).put("stopOffset", report.stopOffset)
                .put("examinedAnchors", report.examinedAnchors)
                .put("rejectedAnchors", report.examinedAnchors - report.pairs.size())
                .put("pairs", pairs).toString();
    }

    static String avcPayload(FileChannel input, FileChannel reference, OutputStream output,
            long offset, long length, boolean search, BooleanSupplier cancelled) throws Exception {
        return avcPayload(input, reference, output, offset, length, search, false, cancelled);
    }

    static String avcPayload(FileChannel input, FileChannel reference, OutputStream output,
            long offset, long length, boolean search, boolean compact, BooleanSupplier cancelled) throws Exception {
        AvcReference config = compact ? AvcReference.readRecord(reference) : AvcReference.read(reference, cancelled);
        byte[] record = config.configurationRecord();
        String configHash = Inspector.toHex(MessageDigest.getInstance("SHA-256").digest(record));
        JSONObject report = new JSONObject().put("offset", offset).put("length", length)
                .put("nalLengthBytes", config.lengthBytes)
                .put("referenceConfigOffset", config.offset).put("referenceConfigBytes", record.length)
                .put("referenceConfigSha256", configHash);
        if (search) {
            AvcSliceCarve.Report result = AvcSliceCarve.carve(input, offset, length, config, output, cancelled);
            JSONArray spans = new JSONArray();
            long copied = 0;
            for (AvcSliceCarve.Span span : result.spans) {
                spans.put(new JSONObject().put("offset", span.offset).put("length", span.length)
                        .put("outputOffset", span.outputOffset).put("units", span.units));
                copied += span.length;
            }
            return report.put("ok", result.idrUnits > 0).put("strategy", "reference-avcc-slice-search")
                    .put("spans", spans).put("matchedSourceBytes", copied)
                    .put("skippedBytes", result.stopOffset - offset - copied)
                    .put("unsearchedBytes", offset + length - result.stopOffset)
                    .put("stopOffset", result.stopOffset).put("stop", result.stop.name())
                    .put("referencePrefixBytes", result.referenceBytes)
                    .put("units", result.units).put("idrUnits", result.idrUnits)
                    .put("probes", result.probes).put("probeBytes", result.probeBytes)
                    .put("limits", new JSONObject().put("spans", AvcSliceCarve.MAX_SPANS)
                            .put("probes", AvcSliceCarve.MAX_PROBES).put("probeBytes", AvcSliceCarve.MAX_PROBE_BYTES)
                            .put("units", AvcSampleRecovery.MAX_UNITS).put("unitBytes", AvcSampleRecovery.MAX_NAL_BYTES)
                            .put("rangeBytes", AvcSampleRecovery.MAX_BYTES))
                    .put("outputBytes", result.outputBytes).toString();
        }
        AvcSampleRecovery.Report result = AvcSampleRecovery.recover(input, offset, length, config, output, cancelled);
        boolean recovered = result.idrUnits > 0;
        return report.put("ok", recovered).put("strategy", "reference-avcc-to-annex-b")
                .put("stopOffset", result.stopOffset).put("stop", result.stop.name())
                .put("referencePrefixBytes", result.referenceBytes)
                .put("units", result.units).put("idrUnits", result.idrUnits)
                .put("outputBytes", recovered ? result.outputBytes : 0).toString();
    }
}
