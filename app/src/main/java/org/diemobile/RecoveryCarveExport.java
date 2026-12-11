// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import org.diemobile.recovery.FragmentCarve;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Stages the derivative and its physical source map together. */
final class RecoveryCarveExport {
    private RecoveryCarveExport() {}

    static PreparedExport prepare(File stage, InputSnapshot source, InputSnapshot initialization,
            long prefixBytes, JSONObject carve, BooleanSupplier cancelled) throws Exception {
        FileRange prefix = new FileRange(initialization.size, 0, prefixBytes);
        FileRange selected = new FileRange(source.size, carve.getLong("offset"), carve.getLong("length"));
        JSONArray pairs = carve.getJSONArray("pairs");
        if (carve.getLong("fileSize") != source.size || prefix.length == 0 || pairs.length() == 0)
            throw new IOException("Fragment report or initialization is unavailable");

        return PreparedExport.streamBytes(stage, "glass-recover-fragment-salvage.zip", "application/zip", output -> {
            try (ZipOutputStream zip = new ZipOutputStream(output)) {
                zip.setLevel(java.util.zip.Deflater.NO_COMPRESSION);
                zip.putNextEntry(new ZipEntry("salvaged-fragments.mp4"));
                RangeAnalysis.copy(initialization.file, prefix, zip, cancelled);
                JSONArray map = new JSONArray();
                long cursor = selected.offset, outputOffset = prefix.length;
                for (int i = 0; i < pairs.length(); i++) {
                    JSONObject pair = pairs.getJSONObject(i);
                    long start = pair.getLong("offset"), moof = pair.getLong("moofBytes");
                    long media = pair.getLong("mdatBytes"), declared = pair.getLong("declaredMdatBytes");
                    int header = pair.getInt("mdatHeaderBytes");
                    long end = selected.offset + selected.length;
                    if (start < cursor || start > end || moof < 8 || moof > end - start
                            || (header != 8 && header != 16) || media <= header || media > end - start - moof
                            || declared < media)
                        throw new IOException("Carved pair lies outside its captured range");
                    boolean repaired = media < declared;
                    if (repaired) {
                        RangeAnalysis.copy(source.file, new FileRange(source.size, start, moof), zip, cancelled);
                        zip.write(FragmentCarve.shortenedMdatHeader(media, header));
                        RangeAnalysis.copy(source.file, new FileRange(source.size, start + moof + header, media - header),
                                zip, cancelled);
                    } else {
                        RangeAnalysis.copy(source.file, new FileRange(source.size, start, moof + media), zip, cancelled);
                    }
                    map.put(new JSONObject().put("sourceOffset", start).put("outputOffset", outputOffset)
                            .put("length", moof + media).put("samples", pair.getLong("samples"))
                            .put("rewrittenMdatHeaderBytes", repaired ? header : 0));
                    outputOffset += moof + media;
                    cursor = start + moof + media;
                }
                zip.closeEntry();
                JSONObject manifest = new JSONObject().put("schemaVersion", 1)
                        .put("strategy", "fmp4-fragment-carve").put("sourceSha256", source.sha256)
                        .put("initializationSha256", initialization.sha256).put("initializationBytes", prefix.length)
                        .put("initializationFromSource", initialization == source)
                        .put("outputBytes", outputOffset).put("decodeStatus", "unverified")
                        .put("copiedPairs", map).put("carve", carve);
                zip.putNextEntry(new ZipEntry("provenance.json"));
                zip.write(manifest.toString(2).getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }, cancelled);
    }
}
