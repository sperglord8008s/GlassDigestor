// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import org.diemobile.recovery.IsoBmffScan;
import org.diemobile.recovery.FragmentLayout;
import org.diemobile.recovery.AdtsScan;
import org.diemobile.recovery.AnnexBScan;
import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.channels.FileChannel;
import java.util.function.BooleanSupplier;

/** JSON adapter for the descriptor-only structural scan. */
final class RecoveryProbe {
    static final int DEFAULT_BOX_LIMIT = 4096;
    static final int MAX_BOX_LIMIT = 65536;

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
        return new JSONObject().put("ok", true).put("strategy", "iso-bmff-top-level")
                .put("boxLimit", limit).put("fileSize", result.fileSize)
                .put("stopOffset", result.stopOffset).put("stop", result.stop.name())
                .put("mediaWithoutObservedMovieBox", result.mediaWithoutObservedMovieBox())
                .put("initializationBytes", FragmentLayout.initializationLength(input, result, cancelled))
                .put("relocatableFragments", FragmentLayout.isRelocatableSequence(input, result, cancelled))
                .put("boxes", boxes).toString();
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
}
