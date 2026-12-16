// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import org.diemobile.recovery.AvcSampleRecovery;
import org.diemobile.recovery.AvcSliceCarve;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Binds the recovered bytes, optional timed derivative and scan map to one export. */
final class RecoveryAvcExport {
    private RecoveryAvcExport() {}

    static void validate(JSONObject result, FileRange range, File raw, boolean search) throws Exception {
        long bytes = result.getLong("outputBytes");
        long stop = result.getLong("stopOffset");
        int prefix = result.getInt("referencePrefixBytes");
        if (result.getLong("offset") != range.offset || result.getLong("length") != range.length
                || stop <= range.offset || stop > range.offset + range.length || prefix <= 0
                || bytes <= prefix || bytes > AvcSampleRecovery.MAX_BYTES || raw.length() != bytes)
            throw new IOException("AVC report differs from the selected range or recovery output");
        if (!search) return;
        JSONArray spans = result.getJSONArray("spans");
        long source = range.offset, output = prefix;
        int units = 0;
        if (spans.length() == 0 || spans.length() > AvcSliceCarve.MAX_SPANS || result.getInt("nalLengthBytes") != 4)
            throw new IOException("Missing or unsupported AVC span map");
        for (int i = 0; i < spans.length(); i++) {
            JSONObject span = spans.getJSONObject(i);
            long start = span.getLong("offset"), length = span.getLong("length");
            int count = span.getInt("units");
            if (start < source || start >= stop || count <= 0 || count > AvcSampleRecovery.MAX_UNITS - units
                    || length < 6L * count || length > stop - start || span.getLong("outputOffset") != output)
                throw new IOException("Invalid AVC source or derivative span");
            source = start + length;
            output += length;
            units += count;
        }
        if (output != bytes || units != result.getInt("units") || bytes - prefix != result.getLong("matchedSourceBytes")
                || stop - range.offset - (bytes - prefix) != result.getLong("skippedBytes")
                || range.offset + range.length - stop != result.getLong("unsearchedBytes"))
            throw new IOException("Incomplete AVC span accounting");
    }

    static PreparedExport prepare(File directory, File raw, File video, JSONObject result,
            BooleanSupplier cancelled) throws Exception {
        FileRange recovered = new FileRange(result.getLong("outputBytes"), 0, result.getLong("outputBytes"));
        JSONObject decode = result.getJSONObject("strictDecode");
        JSONObject timed = decode.optJSONObject("timedMp4");
        boolean includeMp4 = timed != null && timed.optBoolean("ok");
        if (includeMp4 && (!decode.optBoolean("ok") || decode.getLong("sourceBytes") != recovered.length
                || decode.getLong("packetBytes") != recovered.length || video == null || video.length() <= 0
                || video.length() != timed.getLong("outputBytes") || video.length() > 2 * AvcSampleRecovery.MAX_BYTES))
            throw new IOException("MP4 worker report differs from the recovery output");
        result.put("includesEstimatedMp4", includeMp4).put("audioIncluded", false)
                .put("originalTimestampsRecovered", false);
        return PreparedExport.streamBytes(directory, "glass-recover-avc-payload.zip", "application/zip", out -> {
            try (ZipOutputStream zip = new ZipOutputStream(out)) {
                zip.setLevel(java.util.zip.Deflater.NO_COMPRESSION);
                zip.putNextEntry(new ZipEntry("recovered.h264"));
                RangeAnalysis.copy(raw, recovered, zip, cancelled);
                zip.closeEntry();
                if (includeMp4) {
                    zip.putNextEntry(new ZipEntry("estimated-timing.mp4"));
                    RangeAnalysis.copy(video, new FileRange(video.length(), 0, video.length()), zip, cancelled);
                    zip.closeEntry();
                }
                zip.putNextEntry(new ZipEntry("provenance.json"));
                zip.write(result.toString(2).getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }, cancelled);
    }
}
