// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import android.content.Context;
import android.net.Uri;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;

/** SAF acquisition and isolated observations shared by interactive and automatic recovery. */
final class RecoveryDocuments {
    private RecoveryDocuments() {}

    static JSONObject analyzeInput(Context context, BooleanSupplier stop, Uri uri, InputSnapshot input, int limit) throws Exception {
        JSONObject row = new JSONObject().put("name", name(context, uri)).put("size", input.size)
                .put("sha256", input.sha256);
        try (BinaryWorkerClient worker = new BinaryWorkerClient(context, "recovery")) {
            row.put("structure", new JSONObject(worker.scanRecovery(input.file, limit, stop)));
        } catch (Exception error) {
            EvidenceRows.check(stop);
            row.put("error", error.toString());
        }
        if (input.size > MpvDocument.MAX_INPUT_BYTES) {
            return row.put("metadataStatus", "Input exceeds the existing MPV metadata budget");
        }
        try (BinaryWorkerClient worker = new BinaryWorkerClient(context, "mpv")) {
            JSONObject metadata = new JSONObject(worker.scan(input.file, stop));
            JSONObject observed = new JSONObject();
            JSONArray properties = metadata.optJSONArray("properties");
            if (metadata.optBoolean("ok") && properties != null) {
                List<String> fields = Arrays.asList("video-codec", "audio-codec", "width", "height", "track-list");
                for (int i = 0; i < properties.length(); i++) {
                    JSONObject property = properties.getJSONObject(i);
                    String key = property.getString("name");
                    if (fields.contains(key)) {
                        if (property.toString().length() <= 256 * 1024) observed.put(key, property);
                        else observed.put(key, new JSONObject().put("status", "omitted-by-budget"));
                    }
                }
                row.put("metadata", observed);
            } else row.put("metadataStatus", metadata.optString("error", "No media metadata"));
        } catch (Exception error) {
            EvidenceRows.check(stop);
            row.put("metadataStatus", error.toString());
        }
        return row;
    }

    static String name(Context context, Uri uri) {
        try (android.database.Cursor cursor = context.getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0);
        } catch (RuntimeException ignored) {
            // Provider file names are optional.
        }
        return "Selected document";
    }

    static InputSnapshot acquire(Context context, Uri uri, File directory, long maximum, BooleanSupplier stop) throws Exception {
        try (InputStream stream = context.getContentResolver().openInputStream(uri)) {
            if (stream == null) throw new IOException("Selected document is unavailable");
            return InputSnapshot.acquire(stream, directory, maximum, stop);
        }
    }

}
